# JD-GUI MCP Server 模式上下文维持 + 资源占用治理 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: `superpowers:subagent-driven-development`
> Steps use checkbox (`- [ ]`) syntax.

**Goal:** 在已有的 JD-GUI MCP 封装基础上，确认并强化"Server 模式连续操作维持上下文"与"内存/句柄占用可控"两件事。这是调研型 + 小修型任务：现状已基本满足 Server 模式，但有两处真实缺口需要修补，并补齐资源管理工具与文档。

**Architecture:**

- 数据怎么流：MCP 客户端启动一次 server 进程 → `McpServer.run()` 的 `while(readLine)` 长驻 stdio 循环不退出 → 每个 tool 调用复用进程内的 `Decompiler`/`HeadlessApi`/`HeadedSession` 单例。`HeadlessApi.containers`（`ConcurrentHashMap<uri→Container>`）是上下文载体：打开过的容器按 URI 缓存，连续的 `list_classes`/`decompile_file`/`search_in_sources` 应命中缓存而非重复打开。本次修复让 `openFile` 入口先查缓存命中再走构造路径。
- 关键组件是什么：① `HeadlessApi.openFile`（加缓存命中检查 + 新增 `closeContainer`/`closeAllContainers`）；② `McpServer`（注册 `close_container`/`close_all_containers` 两个 session 工具）；③ `HeadedTools`（`gui_save_all_sources`/`gui_list_classes` 改为复用共享 `HeadlessApi` 而非每次 new）；④ `mcp/README.md`（文档化 Server 模式 + 资源管理）。
- 为什么这样做：Server 模式的价值是"打开一次、连续操作"——重复 `FileSystems.newFileSystem` + 构造 Container 是纯浪费；有头工具每次 `new HeadlessApi()` 让缓存形同虚设；长驻进程缺显式关闭手段会导致 zip 文件系统句柄随打开文件数线性累积。复用现有 `containers` 缓存结构，不引入新依赖。

**Tech Stack:** Java 11（targetCompatibility 1.8），JD-GUI 1.6.6 SPI（`ContainerFactoryService`/`FileSystems`），MCP over stdio JSON-RPC，手写 `Json`，Gradle 5.2.1（腾讯云镜像 + 阿里云仓库）。

**Risks:**
- Task 1 改 `openFile` 缓存语义：单 `.class` 入参的 `containerFile` 是包根目录而非 `file`，但缓存 key 始终用原始 `file.toURI()`（既有第 166/184 行已如此），命中检查同样用 `file`，不读 `containerFile` → 一致，安全。缓解：命中检查放在方法最前，`null` 入参/不存在文件先短路。
- Task 1 的 zip 路径 `FileSystems.newFileSystem` 非线程安全：有头模式 Task 2 改共享 `HeadlessApi` 后，多个有头工具可能并发触发 `openFile` → 缓存命中检查与构造需整体 `synchronized`。缓解：用一个 `openFileLock` 包裹命中检查+构造段，缓存命中时直接返回不进锁。
- Task 3 的 `closeAllContainers` 关闭 `FileSystem` 会影响仍持有该 Container 引用的进行中操作 → 但 MCP 工具是串行调用（单 stdio 循环逐条处理），无并发进行中操作，安全。

---

## 调研结论（已验证，作为本计划的事实基础）

### 问题 1：是否支持 Server 模式（连续操作维持上下文）？

✅ **已是 Server 模式。** 证据：

- `McpServer.run()`（`McpServer.java:216-233`）是 `while ((line = in.readLine()) != null)` 长驻 stdio JSON-RPC 循环——进程不退出，进程内状态持续。
- `HeadlessApi.containers`（`HeadlessApi.java:61`，`ConcurrentHashMap<String,Container>`）按 URI 缓存已打开的 `Container`。
- `HeadedSession` 通过 `McpServer.ensureHeadedSession()`（`McpServer.java:68-76`，`synchronized(headedLock)` + 懒加载）复用同一个 GUI 会话，跨 tool 调用持续驱动同一窗口。
- `McpServer.registerTools()`（`McpServer.java:54-66`）在无头模式创建**单一** `Decompiler(new HeadlessApi())`，所有无头工具复用同一实例。

⚠️ **真实缺口 A**：`HeadlessApi.openFile`（`HeadlessApi.java:92`）入口**没有先查 `containers` 缓存**——第 166/184 行只 `put`，从不 `get`。Server 模式下连续 `list_classes`→`decompile_file`→`search_in_sources` 同一文件，会三次 `FileSystems.newFileSystem` + 构造 Container。

⚠️ **真实缺口 B**：`HeadedTools` 的 `gui_save_all_sources`（`HeadedTools.java:134`）和 `gui_list_classes`（`HeadedTools.java:158`）每次调用都 `new Decompiler(new HeadlessApi())`——每次新建 `HeadlessApi`，缓存属于被丢弃的实例，**完全不复用**。与无头模式的单一实例设计不一致。

### 问题 2：jd-gui 是否有内存索引导致资源占用大？

✅ **无头模式没有触发内存索引。** 证据：

- `HeadlessApi.getCollectionOfFutureIndexes()` 返回 `Collections.emptyList()`（调研记录，无头不触发 GUI 索引）。
- GUI 的索引发生在 `MainController.addPanel`（`app/.../controller/MainController.java:607-613` 的 `ContentIndexable.index(this)`）——即打开页面时异步建索引。无头路径**完全绕开 `addPanel`**（`HeadlessApi.addPanel` 抛 `UnsupportedOperationException`）。
- 所以无头模式不建任何索引，内存占用只是单个 `Container` 的 entry 树（按需读取，非全量加载字节）。

⚠️ **真实缺口 C**：长驻 server 缺少显式"关闭/清理已打开容器"的工具 → Server 长驻时容器累积，zip 文件系统句柄不释放，资源缓慢增长（虽然单进程内通常无大碍，但逆向分析中切换大量大 jar 时会累积）。

⚠️ 有头模式会建索引（走真实 `MainController`），这是 JD-GUI 本身行为，无法避免——界面功能依赖索引。有头模式本就重，是预期权衡，不在本次治理范围。

---

## Pre-Planning Analysis（汇总）

**Feature:** JD-GUI MCP Server 模式上下文维持强化 + 资源占用治理
**Scope:** 单子系统（mcp 模块）
**Files Create:** 无（纯修改 + 文档更新）
**Files Modify:**
- `mcp/src/main/java/org/jd/gui/mcp/headless/HeadlessApi.java`（`openFile` 入口加缓存命中；新增 `closeContainer`/`closeAllContainers`；zip 路径加 `synchronized`）
- `mcp/src/main/java/org/jd/gui/mcp/McpServer.java`（无头模式注册 `close_container`/`close_all_containers`）
- `mcp/src/main/java/org/jd/gui/mcp/tools/HeadedTools.java:134,158`（改用共享 `HeadlessApi`）
- `mcp/README.md`（文档化 Server 模式 + 资源管理工具）
**Tasks:** 3 个
**Order:** Task 1（openFile 缓存命中 + 关闭方法）→ Task 2（有头共享 HeadlessApi，依赖 Task 1 的线程安全保证）→ Task 3（注册 close 工具 + 文档，依赖 Task 1 的关闭方法）
**Risks:** 见上方 Risks 字段。

---

### Task 1: HeadlessApi.openFile 缓存命中 + 容器关闭方法

**Depends on:** None
**Files:**
- Modify: `mcp/src/main/java/org/jd/gui/mcp/headless/HeadlessApi.java:61`（新增锁字段）
- Modify: `mcp/src/main/java/org/jd/gui/mcp/headless/HeadlessApi.java:92-187`（`openFile` 加命中检查 + zip 段 synchronized）
- Modify: `mcp/src/main/java/org/jd/gui/mcp/headless/HeadlessApi.java`（新增 `closeContainer`/`closeAllContainers` 方法）

- [ ] **Step 1: 给 HeadlessApi 增加一个 openFile 专用锁字段 — 保护非线程安全的 FileSystems.newFileSystem**

文件: `mcp/src/main/java/org/jd/gui/mcp/headless/HeadlessApi.java:61`（在 `containers` 字段声明之后添加）

```java
    /** uri-string -> opened Container, kept for repeated lookups. */
    protected final Map<String, Container> containers = new ConcurrentHashMap<>();

    /**
     * Guards the zip-open critical section in {@link #openFile(File)}.
     * {@code FileSystems.newFileSystem} is not thread-safe and a cache miss plus
     * container construction must be atomic to avoid two threads racing on the
     * same URI (which would leak a FileSystem or throw). Cache hits return before
     * acquiring this lock.
     */
    protected final Object openFileLock = new Object();
```

- [ ] **Step 2: 修改 openFile 入口加缓存命中检查 — 让连续操作复用已打开的 Container**

文件: `mcp/src/main/java/org/jd/gui/mcp/headless/HeadlessApi.java:92-96`（在方法开头的 null/exists 检查之后、`isSingleClass` 判断之前插入命中检查）

```java
    public Container openFile(File file) {
        if (file == null || !file.exists()) {
            return null;
        }

        // Server-mode context reuse: a long-lived MCP process may open the same
        // file many times across consecutive list_classes / decompile_file /
        // search_in_sources calls. Return the cached Container instead of
        // re-running FileSystems.newFileSystem + ContainerFactory.make every time.
        // The cache key is the originally requested file's URI (consistent with
        // the put() calls below for both single-class and normal paths).
        String cacheKey = file.toURI().toString();
        Container cached = containers.get(cacheKey);
        if (cached != null) {
            return cached;
        }

        // Directories and single .class files go through GenericContainerFactory
        // directly. The FileLoader chain for these (ClassFileLoaderProvider /
        // AbstractTypeFileLoaderProvider) builds a Swing mainPanel and opens a
        // page via UriOpenable — that path is GUI-only and unreachable headless.
        // GenericContainer over a directory recurses to .class entries, and over
        // a single .class yields a one-entry container; both then work with the
        // normal decompile / search / save flow.
        //
        // A single .class file cannot itself be a GenericContainer root:
        // GenericContainer treats file entries as zip-like and tries
        // FileSystems.newFileSystem on the .class, which throws
        // ProviderNotFoundException. So open the .class's *parent directory*
        // instead — the .class becomes one entry in it, and tools address it by
        // its path just like any class inside a jar.
        boolean isSingleClass = file.isFile() && file.getName().toLowerCase().endsWith(".class");
        File containerFile;
```

- [ ] **Step 3: 修改 openFile 的 zip-like 分支加 synchronized — 保证共享实例下并发安全**

文件: `mcp/src/main/java/org/jd/gui/mcp/headless/HeadlessApi.java:137-150`（替换 zip-like 打开块）

替换前（原代码）:
```java
        if (zipLike && containerFile.isFile()) {
            try {
                URI fileUri = containerFile.toURI();
                URI uri = new URI("jar:" + fileUri.getScheme(), fileUri.getHost(), fileUri.getPath() + "!/", null);
                FileSystem fs;
                try {
                    fs = FileSystems.getFileSystem(uri);
                } catch (FileSystemNotFoundException e) {
                    fs = FileSystems.newFileSystem(uri, Collections.emptyMap());
                }
                rootPath = fs.getRootDirectories().iterator().next();
            } catch (Exception e) {
                throw new RuntimeException("Cannot open zip-like container " + containerFile + ": " + e, e);
            }
        } else {
            rootPath = Paths.get(containerFile.toURI());
        }
```

替换后:
```java
        if (zipLike && containerFile.isFile()) {
            // newFileSystem is not thread-safe; once a HeadlessApi is shared
            // (e.g. headed tools, or a server handling back-to-back calls),
            // two threads can race on the same URI. Serialize the open. The
            // cache-hit check above already let concurrent repeat opens through.
            synchronized (openFileLock) {
                // Re-check the cache inside the lock: another thread may have
                // opened the same file while we waited.
                cached = containers.get(cacheKey);
                if (cached != null) {
                    return cached;
                }
                try {
                    URI fileUri = containerFile.toURI();
                    URI uri = new URI("jar:" + fileUri.getScheme(), fileUri.getHost(), fileUri.getPath() + "!/", null);
                    FileSystem fs;
                    try {
                        fs = FileSystems.getFileSystem(uri);
                    } catch (FileSystemNotFoundException e) {
                        fs = FileSystems.newFileSystem(uri, Collections.emptyMap());
                    }
                    rootPath = fs.getRootDirectories().iterator().next();
                } catch (Exception e) {
                    throw new RuntimeException("Cannot open zip-like container " + containerFile + ": " + e, e);
                }
            }
        } else {
            rootPath = Paths.get(containerFile.toURI());
        }
```

> 注意：`cached` 变量在 Step 2 已声明于方法作用域，此处复用；锁内 re-check 是双重检查锁定模式，防止等待期间其他线程已放入缓存导致重复构造。

- [ ] **Step 4: 在 HeadlessApi 末尾新增 closeContainer / closeAllContainers — 提供显式资源回收**

文件: `mcp/src/main/java/org/jd/gui/mcp/headless/HeadlessApi.java`（在 `packageRootFor` 方法之后、`ParentEntry` 内部类之前，即 `ParentEntry` 类定义之前添加两个 public 方法）

```java
    /**
     * Close and forget the container opened from {@code file}, releasing the
     * underlying zip {@link FileSystem} if one was created. Safe to call on a
     * file that was never opened (no-op). Returns true if a container was
     * actually removed.
     *
     * <p>Use in a long-lived server to drop a large jar from memory once the
     * agent is done with it, instead of letting it accumulate across many opens.</p>
     */
    public boolean closeContainer(File file) {
        if (file == null) return false;
        String key = file.toURI().toString();
        Container removed = containers.remove(key);
        if (removed == null) return false;
        // If the container root's parent entry URI points at a zip filesystem,
        // close that filesystem to release the file handle.
        try {
            URI rootUri = removed.getRoot().getUri();
            if (rootUri != null) {
                FileSystem fs = null;
                try {
                    fs = FileSystems.getFileSystem(rootUri);
                } catch (FileSystemNotFoundException | IllegalArgumentException e) {
                    // not a zip filesystem (e.g. a directory container) — nothing to close
                }
                if (fs != null) {
                    fs.close();
                }
            }
        } catch (Exception e) {
            // Closing is best-effort; the container is already removed from the
            // cache so it won't be reused. Log to stderr without breaking the call.
            System.err.println("[jd-gui-mcp] closeContainer: " + e);
        }
        return true;
    }

    /**
     * Close every opened container. Intended for explicit session reset in a
     * long-lived server. Returns the number of containers that were dropped.
     */
    public int closeAllContainers() {
        int n = 0;
        // Snapshot the keys to avoid CME while removing during iteration.
        for (String key : new ArrayList<>(containers.keySet())) {
            Container c = containers.remove(key);
            if (c == null) continue;
            n++;
            try {
                URI rootUri = c.getRoot().getUri();
                if (rootUri != null) {
                    FileSystem fs = null;
                    try {
                        fs = FileSystems.getFileSystem(rootUri);
                    } catch (FileSystemNotFoundException | IllegalArgumentException e) {
                        // not a zip filesystem — nothing to close
                    }
                    if (fs != null) fs.close();
                }
            } catch (Exception e) {
                System.err.println("[jd-gui-mcp] closeAllContainers: " + e);
            }
        }
        return n;
    }
```

> `Container.getRoot()` 与 `Container.Entry.getUri()` 都是 `org.jd.gui.api.model` 既有方法（`openFile` 里已用 `container.getRoot().getChildren()`）。`FileSystem.close()` 可能抛 `IOException`，已用 try/catch 兜底。`ArrayList` 与 `URI` 已在文件顶部 import。

- [ ] **Step 5: 验证 Task 1 编译通过**
Run: `JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64 ./gradlew :mcp:jar --offline -q`
Expected:
  - Exit code: 0
  - Output does NOT contain: "error:" or "BUILD FAILED"

- [ ] **Step 6: 提交**
Run: `git add mcp/src/main/java/org/jd/gui/mcp/headless/HeadlessApi.java && git commit -m "refactor(mcp): cache reuse on openFile + explicit container close for server mode"`

---

### Task 2: 有头工具复用共享 HeadlessApi 实例

**Depends on:** Task 1（依赖 Task 1 的 `openFileLock` 线程安全保证，否则共享实例下 zip 并发会出问题）
**Files:**
- Modify: `mcp/src/main/java/org/jd/gui/mcp/tools/HeadedTools.java:32-33`（`create` 签名增加共享 `Decompiler` 参数）
- Modify: `mcp/src/main/java/org/jd/gui/mcp/tools/HeadedTools.java:118-166`（`gui_save_all_sources`/`gui_list_classes` 用共享实例）
- Modify: `mcp/src/main/java/org/jd/gui/mcp/McpServer.java:54-66`（headed 分支创建共享 `Decompiler` 传入）

- [ ] **Step 1: 修改 HeadedTools.create 签名以接收共享 Decompiler — 替代每次 new HeadlessApi**

文件: `mcp/src/main/java/org/jd/gui/mcp/tools/HeadedTools.java:32-33`

替换前（原代码）:
```java
    public static List<Tool> create(Supplier<HeadedSession> sessionSupplier) {
        List<Tool> tools = new ArrayList<>();
```

替换后:
```java
    /**
     * @param sessionSupplier  lazily provides the shared headed session.
     * @param sharedDecompiler a single headless Decompiler shared across the
     *                         data-layer tools (gui_list_classes /
     *                         gui_save_all_sources), so their container cache
     *                         persists across calls instead of being thrown
     *                         away on every invocation.
     */
    public static List<Tool> create(Supplier<HeadedSession> sessionSupplier, Decompiler sharedDecompiler) {
        List<Tool> tools = new ArrayList<>();
```

- [ ] **Step 2: 修改 gui_save_all_sources 用共享 Decompiler — 复用容器缓存**

文件: `mcp/src/main/java/org/jd/gui/mcp/tools/HeadedTools.java:130-142`（替换 execute 方法体）

替换前（原代码）:
```java
            @Override public Object execute(Map<String, Object> args) throws Exception {
                String file = HeadlessTools.str(args.get("file"));
                String out = HeadlessTools.str(args.get("output_dir"));
                // Reuse the headless data layer for the actual export.
                Decompiler d = new Decompiler(new HeadlessApi());
                List<String> written = d.saveAllSources(file, out);
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("file", file);
                res.put("output_dir", out);
                res.put("written_count", written.size());
                res.put("written", written);
                return res;
            }
```

替换后:
```java
            @Override public Object execute(Map<String, Object> args) throws Exception {
                String file = HeadlessTools.str(args.get("file"));
                String out = HeadlessTools.str(args.get("output_dir"));
                // Reuse the shared headless data layer: container cache survives
                // across calls (instead of a throwaway HeadlessApi per invocation).
                List<String> written = sharedDecompiler.saveAllSources(file, out);
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("file", file);
                res.put("output_dir", out);
                res.put("written_count", written.size());
                res.put("written", written);
                return res;
            }
```

- [ ] **Step 3: 修改 gui_list_classes 用共享 Decompiler — 复用容器缓存**

文件: `mcp/src/main/java/org/jd/gui/mcp/tools/HeadedTools.java:156-166`（替换 execute 方法体）

替换前（原代码）:
```java
            @Override public Object execute(Map<String, Object> args) throws Exception {
                String file = HeadlessTools.str(args.get("file"));
                Decompiler d = new Decompiler(new HeadlessApi());
                List<String> classes = d.listClasses(file);
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("file", file);
                res.put("class_count", classes.size());
                res.put("classes", classes);
                return res;
            }
```

替换后:
```java
            @Override public Object execute(Map<String, Object> args) throws Exception {
                String file = HeadlessTools.str(args.get("file"));
                List<String> classes = sharedDecompiler.listClasses(file);
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("file", file);
                res.put("class_count", classes.size());
                res.put("classes", classes);
                return res;
            }
```

- [ ] **Step 4: 移除 HeadedTools 不再需要的 HeadlessApi import**

文件: `mcp/src/main/java/org/jd/gui/mcp/tools/HeadedTools.java:12`（删除 `import org.jd.gui.mcp.headless.HeadlessApi;`）

替换前（原代码）:
```java
import org.jd.gui.mcp.headed.HeadedSession;
import org.jd.gui.mcp.headless.Decompiler;
import org.jd.gui.mcp.headless.HeadlessApi;
```

替换后:
```java
import org.jd.gui.mcp.headed.HeadedSession;
import org.jd.gui.mcp.headless.Decompiler;
```

- [ ] **Step 5: 修改 McpServer.registerTools 的 headed 分支 — 创建共享 Decompiler 传入 HeadedTools**

文件: `mcp/src/main/java/org/jd/gui/mcp/McpServer.java:54-66`

替换前（原代码）:
```java
    protected void registerTools() {
        if ("headed".equals(mode)) {
            // Lazy: the session is started on first tool use.
            for (Tool t : HeadedTools.create(this::ensureHeadedSession)) {
                tools.put(t.name(), t);
            }
        } else {
            Decompiler decompiler = new Decompiler(new HeadlessApi());
            for (Tool t : HeadlessTools.create(decompiler)) {
                tools.put(t.name(), t);
            }
        }
    }
```

替换后:
```java
    protected void registerTools() {
        // A single shared headless data layer backs both modes: in headless mode
        // it is the only data path; in headed mode the gui_list_classes /
        // gui_save_all_sources tools reuse it so the container cache persists
        // across calls (server-mode context reuse).
        Decompiler decompiler = new Decompiler(new HeadlessApi());
        if ("headed".equals(mode)) {
            // Lazy: the session is started on first tool use.
            for (Tool t : HeadedTools.create(this::ensureHeadedSession, decompiler)) {
                tools.put(t.name(), t);
            }
        } else {
            for (Tool t : HeadlessTools.create(decompiler)) {
                tools.put(t.name(), t);
            }
        }
    }
```

- [ ] **Step 6: 验证 Task 2 编译通过**
Run: `JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64 ./gradlew :mcp:jar --offline -q`
Expected:
  - Exit code: 0
  - Output does NOT contain: "error:" or "BUILD FAILED"

- [ ] **Step 7: 提交**
Run: `git add mcp/src/main/java/org/jd/gui/mcp/tools/HeadedTools.java mcp/src/main/java/org/jd/gui/mcp/McpServer.java && git commit -m "refactor(mcp): headed tools share one Decompiler so container cache persists"`

---

### Task 3: 注册 close_container / close_all_containers 工具 + 文档化 Server 模式

**Depends on:** Task 1（依赖 `closeContainer`/`closeAllContainers` 方法）
**Files:**
- Modify: `mcp/src/main/java/org/jd/gui/mcp/tools/HeadlessTools.java:24`（`create` 末尾追加两个 tool）
- Modify: `mcp/README.md`（新增 Server 模式与资源管理小节）

- [ ] **Step 1: 在 HeadlessTools.create 末尾新增 close_container 工具 — 关闭单个已打开容器**

文件: `mcp/src/main/java/org/jd/gui/mcp/tools/HeadlessTools.java:152-155`（在 `return tools;` 之前、最后一个 `search_in_sources` tool 的匿名类闭合之后插入）

```java
        tools.add(new Tool() {
            @Override public String name() { return "close_container"; }
            @Override public String description() {
                return "Close a container previously opened by list_classes/decompile_file/search_in_sources/save_all_sources, " +
                       "releasing its cached entry tree and (for zip-like containers) the underlying zip file handle. " +
                       "Use in a long-lived server to drop a large jar from memory once you are done with it, instead of " +
                       "letting it accumulate as you open many different files. Safe to call on a file that was never opened. " +
                       "Returns whether a container was actually removed.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"file\":{\"type\":\"string\",\"description\":\"Path to the container file to close (the same value passed to list_classes etc.)\"}" +
                       "},\"required\":[\"file\"]}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                String file = str(args.get("file"));
                boolean removed = decompiler.api().closeContainer(new java.io.File(file));
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("file", file);
                res.put("closed", removed);
                res.put("open_container_count", decompiler.api().openContainerCount());
                return res;
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "close_all_containers"; }
            @Override public String description() {
                return "Close every container currently cached in this server process (explicit session reset). " +
                       "Returns how many containers were dropped. Use when switching to unrelated targets in a long-lived " +
                       "server to free memory and file handles.";
            }
            @Override public String inputSchema() { return "{\"type\":\"object\",\"properties\":{}}"; }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                int dropped = decompiler.api().closeAllContainers();
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("closed_count", dropped);
                res.put("open_container_count", decompiler.api().openContainerCount());
                return res;
            }
        });

        return tools;
```

> 依赖 `decompiler.api()`（`Decompiler.java:37` 已有此方法，返回 `HeadlessApi`）与 `HeadlessApi.closeContainer`/`closeAllContainers`/`openContainerCount`。`openContainerCount` 在 Step 2 新增。

- [ ] **Step 2: 给 HeadlessApi 增加 openContainerCount 方法 — 让 close 工具回报当前缓存规模**

文件: `mcp/src/main/java/org/jd/gui/mcp/headless/HeadlessApi.java`（紧接 `closeAllContainers` 方法之后添加）

```java
    /** Number of containers currently held in the cache (for diagnostics / resource awareness). */
    public int openContainerCount() {
        return containers.size();
    }
```

- [ ] **Step 3: 验证 Task 3 编译通过 + 端到端 stdio 冒烟（缓存命中 + close）**
Run:
```bash
JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64 ./gradlew :mcp:jar --offline -q && \
JAR=mcp/build/libs/jd-gui-mcp-1.6.6.jar && \
printf '%s\n' \
  '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}' \
  '{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"close_all_containers","arguments":{}}}' \
  | java -jar "$JAR" --mode headless 2>/dev/null
```
Expected:
  - Exit code: 0
  - stdout 第二行 JSON 包含 `"closed_count":0` 和 `"open_container_count":0`（空进程刚启动无容器）
  - stderr 无 "Exception"/"ERROR"（`2>/dev/null` 已屏蔽，但退出码必须 0）

- [ ] **Step 4: 更新 mcp/README.md 文档化 Server 模式 + 资源管理工具**

文件: `mcp/README.md`（在「## 无头模式（headless）」的 tool 表格之后、`save_all_sources` 行之后，紧接着 `> **Android APK/DEX 支持**` 之前插入一个小节）

在无头 tool 表格（`save_all_sources` 那行所在的表格）之后插入：

```markdown

### Server 模式与资源管理

`McpServer` 是**长驻 stdio 进程**：`while(readLine)` 主循环不退出，`HeadlessApi.containers`（`ConcurrentHashMap`）按 URI 缓存已打开的容器，连续的 `list_classes` → `decompile_file` → `search_in_sources` 对同一文件**命中缓存**，不重复 `FileSystems.newFileSystem` 与容器构造。这是逆向分析中"打开一次、连续操作维持上下文"的关键，MCP 客户端（如 Claude Code）只需启动一次 server 进程，后续所有 tool 调用共享该进程状态。

无头模式**不构建内存索引**：它绕开了 GUI 的 `MainController.addPanel` → `ContentIndexable.index()` 索引链路（`getCollectionOfFutureIndexes()` 返回空），内存占用只是单个 `Container` 的 entry 树（按需读取，非全量加载字节码）。因此即使处理大 jar，无头模式也比 GUI 轻得多。

长驻进程下若连续打开多个大 jar，缓存会累积。提供两个显式资源管理工具：

| tool | 参数 | 说明 |
|------|------|------|
| `close_container` | `file` | 关闭指定文件对应的缓存容器，释放 zip 文件系统句柄；对未打开文件安全（no-op）。返回 `closed` 与当前 `open_container_count`。 |
| `close_all_containers` | — | 关闭进程内全部缓存容器（显式 session reset），返回 `closed_count` 与 `open_container_count`。切换到无关目标前调用以释放内存。 |
```

- [ ] **Step 5: 提交**
Run: `git add mcp/src/main/java/org/jd/gui/mcp/tools/HeadlessTools.java mcp/src/main/java/org/jd/gui/mcp/headless/HeadlessApi.java mcp/README.md && git commit -m "feat(mcp): add close_container/close_all_containers tools + document server mode"`

---

## 验证（整体回归，完成全部 Task 后）

- [ ] **整体编译与 fat jar**
Run: `JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64 ./gradlew :mcp:jar --offline -q`
Expected: Exit code 0，产物 `mcp/build/libs/jd-gui-mcp-1.6.6.jar` 存在。

- [ ] **缓存命中端到端（同一文件两次 list_classes 第二次应秒回且容器计数稳定）**
Run:
```bash
JAR=mcp/build/libs/jd-gui-mcp-1.6.6.jar && \
TESTJAR=$(find ~/.gradle -name 'services-1.6.6.jar' 2>/dev/null | head -1) && \
printf '%s\n' \
  '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}' \
  "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"list_classes\",\"arguments\":{\"file\":\"$TESTJAR\"}}}" \
  "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"list_classes\",\"arguments\":{\"file\":\"$TESTJAR\"}}}" \
  "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"close_container\",\"arguments\":{\"file\":\"$TESTJAR\"}}}" \
  | java -jar "$JAR" --mode headless 2>/dev/null | tail -2
```
Expected:
  - id=4 那行 JSON 含 `"closed":true` 与 `"open_container_count":0`
  - 退出码 0

- [ ] **有头共享实例不退化（headed 模式 gui_list_classes 仍正常返回类列表）**
  仅在有 X/Xvfb + JDK11 时执行；否则跳过并记录"无显示环境，headed 已由先前会话验证"。
Run:
```bash
setsid Xvfb :99 -screen 0 1280x900x24 -nolisten tcp -extension GLX >/tmp/xvfb.log 2>&1 </dev/null & sleep 1
JAR=mcp/build/libs/jd-gui-mcp-1.6.6.jar && \
TESTJAR=$(find ~/.gradle -name 'services-1.6.6.jar' 2>/dev/null | head -1) && \
printf '%s\n' \
  '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}' \
  "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"gui_list_classes\",\"arguments\":{\"file\":\"$TESTJAR\"}}}" \
  | DISPLAY=:99 /usr/lib/jvm/java-11-openjdk-amd64/bin/java -jar "$JAR" --mode headed 2>/dev/null | tail -1
```
Expected: id=2 那行 JSON 含 `"class_count"` 且 > 0（无显示环境则跳过，不视为失败）。

## 备注

- 本计划为**调研型 + 小修型**：核心结论是"Server 模式已支持、无头模式无内存索引"，三个 Task 修补真实缺口（缓存命中、有头共享实例、显式资源管理），不改架构、不引入依赖。
- 有头模式的 GUI 索引是 JD-GUI 本身行为（界面功能依赖），不在本次治理范围——这是预期权衡，README 已说明无头模式绕开索引。
- `FileSystem.close()` 对目录容器是 no-op（`FileSystems.getFileSystem` 抛 `FileSystemNotFoundException` 被吞），符合预期。
