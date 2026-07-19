# JD-GUI MCP Server

把 JD-GUI 封装为面向 AI（MCP）调用的服务，分为 **无头模式** 和 **有头模式** 两种，分别解决不同场景。

| 模式 | 是否需要图形环境 | 场景 |
|------|------------------|------|
| **headless**（无头） | 否，无需 X / Xvfb | 批量反编译、检索、导出源码；可在 CI、无显示服务器、容器中运行。只要"源码/索引结果"，不要界面。**支持 Android `.apk`/`.dex`**（内置 dex2jar 自动转字节码）。 |
| **headed**（有头） | 是，需 X 或 Xvfb | 自动化驱动**已存在的 JD-GUI 界面**，界面随操作真实变化并回传截图。需要像人一样在真实界面里探索、定位、对照查看。 |

两种模式共用同一个 JD-GUI 工程与 JD-Core 反编译引擎，不重复造轮子。

> **AI 使用技能**：本仓库整体是一个可安装的 Claude Code **Plugin + Marketplace**（捆绑无头 MCP server，装了即用）。插件清单见 [`.claude-plugin/plugin.json`](../.claude-plugin/plugin.json)、市场清单见 [`.claude-plugin/marketplace.json`](../.claude-plugin/marketplace.json)、Skill 文档见 [`skills/jd-gui-decompiler/SKILL.md`](../skills/jd-gui-decompiler/SKILL.md)。安装见根目录 [README](../README.md#作为-claude-code-插件安装)。

## 构建

```bash
# 需要 JDK 11+（构建脚本 targetCompatibility=1.8）
./gradlew :mcp:jar
# 产物：mcp/build/libs/jd-gui-mcp-1.6.6.jar
```

> 仓库已配置阿里云 + mavenCentral 镜像，无需访问已停用的 jcenter。

## 无头模式（headless）

```bash
java -jar mcp/build/libs/jd-gui-mcp-1.6.6.jar --mode headless
```

通过 stdio 的 JSON-RPC 暴露以下 tool：

| tool | 参数 | 说明 |
|------|------|------|
| `inspect` | `file` | 轻量概览：容器类型、类数、顶层包。比 list_classes 快得多，用于摸底决定下一步。 |
| `list_classes` | `file` | 列出容器（jar/apk/war/ear/dir/class）内所有 entry。返回 `classes`（干净的 `.class` 路径列表，可直接作为 `decompile_file` 的 `entry`）+ `entries`（结构化 `{path,dir,size}`）+ `class_count`/`entry_count`。路径无前导空格，可原样回传。 |
| `decompile_file` | `file`,`entry?` | 反编译单个 `.class` 为 Java 源码并返回（直接驱动 JD-Core）。省略 `entry` 时反编译首个顶层类。`entry` 也可来自 `search_in_sources` 命中的 `path`。 |
| `search_in_sources` | `file`,`query`,`case_sensitive?`,`entry_filter?`,`max_results?` | 反编译全部类后按子串 grep，返回**行级命中** `matches[{path,line,text}]` + 命中文件列表 `files`。默认大小写不敏感；`entry_filter` 限定包/类前缀，大 jar 只扫相关部分；`max_results` 默认 200，超出置 `truncated=true`（文件数仍全量统计）。 |
| `save_all_sources` | `file`,`output_dir` | 把整个容器的源码导出到目录（等价于 GUI 的 "Save All Sources"），返回写入文件列表。 |

无头路径直接走 `ContainerFactoryService` / `SourceSaverService` / JD-Core，绕开所有 Swing/View 代码，因此无需任何图形环境。

### Server 模式与资源管理

`McpServer` 是**长驻 stdio 进程**：`while(readLine)` 主循环不退出，`HeadlessApi.containers`（`ConcurrentHashMap`）按 URI 缓存已打开的容器，连续的 `list_classes` → `decompile_file` → `search_in_sources` 对同一文件**命中缓存**，不重复 `FileSystems.newFileSystem` 与容器构造。这是逆向分析中"打开一次、连续操作维持上下文"的关键——MCP 客户端（如 Claude Code）只需启动一次 server 进程，后续所有 tool 调用共享该进程状态。有头模式的 `gui_list_classes` / `gui_save_all_sources` 也复用同一 `Decompiler`，缓存跨调用持续生效。

无头模式**不构建内存索引**：它绕开了 GUI 的 `MainController.addPanel` → `ContentIndexable.index()` 索引链路（`getCollectionOfFutureIndexes()` 返回空），内存占用只是单个 `Container` 的 entry 树（按需读取，非全量加载字节码）。因此即使处理大 jar，无头模式也比 GUI 轻得多。

长驻进程下若连续打开多个大 jar，缓存会累积。提供两个显式资源管理工具：

| tool | 参数 | 说明 |
|------|------|------|
| `close_container` | `file` | 关闭指定文件对应的缓存容器，释放 zip 文件系统句柄；对未打开文件安全（no-op）。返回 `closed` 与当前 `open_container_count`。 |
| `close_all_containers` | — | 关闭进程内全部缓存容器（显式 session reset），返回 `closed_count` 与 `open_container_count`。切换到无关目标前调用以释放内存。 |

> **Android APK/DEX 支持**：JD-GUI/JD-Core 本身只认 JVM 字节码（jar/war/ear/dir/class）。无头模式内置 **dex2jar**（`com.googlecode.d2j`，随 fat jar 打包），打开 `.apk`/`.dex` 时先把 Dalvik 字节码翻译成临时 `.class` jar（多 dex 感知），再交给 JD-Core，对所有工具**完全透明**——直接传 apk 路径即可 `inspect`/`list_classes`/`decompile_file`/`search_in_sources`/`save_all_sources`。转换结果按文件指纹缓存，重复调用不重复翻译。
>
> **错误呈现**：工具级失败（文件不存在、entry 路径错误、query 为空等）返回 `isError:true` 的文本内容（而非 JSON-RPC 协议错误），AI 可读到具体提示并纠正调用，例如 `Entry not found: '...'. Use list_classes to get exact entry paths`。
>
> **单 `.class` 与目录**：无头模式直接以目录或单个 `.class` 作为容器（绕开 GUI 耦合的 FileLoader）。单 `.class` 会按字节码里声明的 package 自动回溯到包根目录打开，entry 路径与 jar 内一致（如 `com/example/Foo.class`）。

## 有头模式（headed）

有头模式**不开发新界面**，而是启动并驱动 JD-GUI 已有的 Swing 窗口（`MainController` + `MainView`），AI 通过工具操作界面，界面随之变化，每步回传截图。

```bash
# 服务器（有真实显示器时）
java -jar mcp/build/libs/jd-gui-mcp-1.6.6.jar --mode headed

# 无显示器的服务器：用 Xvfb 提供虚拟显示
Xvfb :99 -screen 0 1280x900x24 -nolisten tcp &
DISPLAY=:99 java -jar mcp/build/libs/jd-gui-mcp-1.6.6.jar --mode headed
```

有头模式覆盖**用户在界面里能手动做的全部操作**，共 17 个工具。每个操作工具都返回操作后界面的截图，AI 可据此确认操作生效。

**详细的 AI 操作指引见 [docs/headed-guide.md](docs/headed-guide.md)**（界面结构、按场景的典型流程、操作顺序约束、常见问题）。

| tool | 参数 | 对应的手动操作 |
|------|------|----------------|
| `gui_open_file` | `file` | File > Open：打开 jar/apk/war/dir/class，界面出现树 |
| `gui_open_class` | `file`,`entry` | 树里双击类：源码在新标签页打开并成为当前页 |
| `gui_screenshot` | — | 截取当前主窗口 |
| `gui_get_current_source` | — | 读取当前标签页源码文本（比读截图更准） |
| `gui_list_classes` | `file` | 列出容器内全部类 entry（复用无头数据层，便于先选类） |
| `gui_list_tabs` | — | 列出当前打开的**类标签页**标题与 0-based 索引 |
| `gui_select_tab` | `index` | 点击切换到第 N 个类标签页 |
| `gui_close_tab` | — | File > Close：关闭当前类标签页 |
| `gui_find` | `text`,`case_sensitive?`,`direction?` | Edit > Find：查找、高亮、跳到下/上一个匹配 |
| `gui_go_to_line` | `line` | Navigation > Go to Line：跳到指定行 |
| `gui_select_all` | — | Edit > Select All：全选当前源码 |
| `gui_copy` | — | Edit > Copy：复制选区到剪贴板 |
| `gui_navigate` | `direction`(forward/back) | Navigation > Forward/Back：浏览器式历史前进/后退 |
| `gui_open_type` | `name` | Navigation > Open Type：真实对话框填类名→打开（依赖索引就绪） |
| `gui_search` | `query` | Search > Search：真实对话框在常量池搜索→自动选中首个结果→Open 打开（默认 Type 类别，依赖索引就绪） |
| `gui_trigger_menu` | `menu`,`item` | 兜底：按菜单名+项名触发任意菜单项（Exit/Preferences/About…） |
| `gui_save_all_sources` | `file`,`output_dir` | 导出全部源码到目录（复用无头数据层，避免文件对话框阻塞） |

有头模式支持**连续操作**：工具在同一个 GUI 会话上累积生效，每步操作界面都会真实变化并回传截图。典型连续流程：`gui_open_file`（打开 jar，界面出现树）→ `gui_list_classes`（挑一个类）→ `gui_open_class`（界面切换到该类源码标签页）→ `gui_find`/`gui_go_to_line`（在源码里定位）→ `gui_open_class` 切到另一个类 → `gui_navigate back`（回到上一个类）→ `gui_list_tabs`/`gui_select_tab`/`gui_close_tab`（管理标签页）……AI 像人在界面里逐步操作一样。

> **标签页语义**：打开 jar 后，每个双击打开的类是当前容器面板**内层**的一个标签页；`gui_list_tabs`/`gui_select_tab`/`gui_close_tab` 都作用于这些**类标签页**（标题即类名），与用户认知一致。

截图通过 `frame.paint()` 直接渲染到 `BufferedImage`，在 Xvfb 下也能稳定捕获已打开的内容。

> **运行环境注意（重要）**：有头模式需要带 headful AWT 原生库（`libawt_xawt.so`）的 JDK。本机默认 `java` 是 **JDK 21 无头版**（缺该库，`isHeadless` 恒为 true → `HeadlessException`），必须用 **JDK 11** 运行：`/usr/lib/jvm/java-11-openjdk-amd64/bin/java`。Xvfb 若因 nvidia EGL 崩溃（signal 6），加 `-extension GLX` 禁用 GLX 扩展。

## 接入 Claude Code

```bash
# 无头（推荐默认）
claude mcp add jdgui -- java -jar /绝对路径/jd-gui-mcp-1.6.6.jar --mode headless

# 有头（需 Xvfb）
claude mcp add jdgui-headed -- sh -c 'DISPLAY=:99 java -jar /绝对路径/jd-gui-mcp-1.6.6.jar --mode headed'
```

接入后，Claude 可直接调用上述 tool 反编译类、检索、导出，或驱动 GUI 并查看截图。

## 架构

```
mcp/src/main/java/org/jd/gui/mcp/
  McpServer.java            stdio JSON-RPC 主循环，按 --mode 分发 tool
  Json.java                 手写最小 JSON 解析/序列化（无外部依赖）
  tools/Tool.java           tool 接口
  tools/HeadlessTools.java  无头 tool 集合
  tools/HeadedTools.java    有头 tool 集合
  headless/HeadlessApi.java implements org.jd.gui.api.API 的无头实现（剥离 Swing）
  headless/Decompiler.java  打开容器→遍历 entry→反编译→返回/写盘（apk/dex 先转 jar）
  headless/DexConverter.java Android .apk/.dex → JVM .class jar（dex2jar，多 dex 感知 + 缓存）
  headed/HeadedSession.java 启动 MainController+MainView，操作+截图
```

核心思路：

- **无头**：写一个剥离了 `mainView`/`JOptionPane`/`JFileChooser` 的 `API` 实现（`HeadlessApi`），复用全部 SPI 服务（`FileLoaderService`、`ContainerFactoryService`、`SourceSaverService`）与 JD-Core 引擎。反编译直接调 `ClassFileToJavaSourceDecompiler.decompile`，与 GUI 的 `ClassFileSourceSaverProvider` 同一条引擎路径。
- **有头**：复用 `MainController`/`MainView`（本就是为操作界面设计的），通过其 public 方法 `openFile` 等驱动界面，`frame.paint()` 截图回传；数据获取（源码/导出）复用无头层，避免 GUI 对话框阻塞。
