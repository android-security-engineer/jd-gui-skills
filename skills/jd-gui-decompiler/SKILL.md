---
name: jd-gui-decompiler
description: 反编译 Java/Android 字节码查看源码。列出 jar/apk 内的类、反编译单个类为 Java 源码、跨全部反编译源码做行级关键字检索、把整包源码批量导出为 .java。支持 jar/war/ear/zip/目录/单个 .class 以及 Android .apk/.dex（内置 dex2jar 自动转换）。当需要看某个 jar/apk/war 里类的 Java 源码、在反编译结果里搜关键字、逆向分析 Android 包、或批量导出源码时使用。本插件已捆绑并自动注册无头 MCP server（工具：list_classes / decompile_file / search_in_sources / save_all_sources），无需图形环境即可直接调用。
---

# JD-GUI 反编译器（Skill + 捆绑 MCP）

本 Skill 随 `jd-gui-decompiler` 插件分发，插件已捆绑一个**无头 JD-GUI MCP server** 并自动注册。安装插件后，下面四个工具即可直接调用，无需手动构建或配置。

支持容器：`jar` / `war` / `ear` / `zip` / 目录 / 单个 `.class`，以及 Android **`.apk` / `.dex`**（无头层内置 dex2jar，先把 Dalvik 字节码转成临时 class jar 再反编译，对所有工具透明）。

> 有 GUI 需求（像人一样在真实 JD-GUI 窗口里探索并回传截图）时另有**有头模式**，见 [`../../mcp/docs/headed-guide.md`](../../mcp/docs/headed-guide.md)。有头模式需 X/Xvfb + JDK 11，不随插件自动注册，按该手册手动启动。

---

## 安装（用户侧）

本插件通过 Claude Code plugin marketplace 分发，MCP server 随插件捆绑（`lib/jd-gui-mcp-1.6.6.jar`），装完即用，**运行只需 PATH 上有 `java`（JRE 8+ 即可，无头模式不依赖 AWT）**。

```
# 1) 添加 marketplace（GitHub 或本地路径均可）
/plugin marketplace add android-security-engineer/jd-gui-skills
#   本地开发：/plugin marketplace add /path/to/jd-gui-skills

# 2) 安装插件（插件名@marketplace名）
/plugin install jd-gui-decompiler@jd-gui-marketplace
```

安装后重启会话，MCP server `jdgui` 自动就绪，四个工具可直接调用。

---

## 四个工具

| 工具 | 参数 | 作用 |
|------|------|------|
| `list_classes` | `file` | 列出容器内全部 entry。返回 `classes`（干净 `.class` 路径列表，**可直接作为 `decompile_file` 的 `entry`**）+ `entries`（`{path,dir,size}`）+ `class_count`/`entry_count`。路径无前导空格，原样回传。 |
| `decompile_file` | `file`, `entry?` | 反编译单个 `.class` 为 Java 源码（直接驱动 JD-Core）。省略 `entry` 反编译首个顶层类。 |
| `search_in_sources` | `file`, `query`, `case_sensitive?`, `max_results?` | 反编译全部类后按子串 **行级 grep**，返回 `matches[{path,line,text}]` + 命中文件 `files` + `file_hit_count`/`match_count`/`truncated`。默认大小写不敏感；`max_results` 默认 200，超出置 `truncated=true`（文件数仍全量统计）。 |
| `save_all_sources` | `file`, `output_dir` | 把整包源码导出到目录（等价 GUI 的 "Save All Sources"），返回写入文件列表。 |

### 标准工作流

```
1. list_classes(file)                              → 拿到 classes 列表，挑目标类
2. decompile_file(file, entry=<classes里的路径>)    → 读单个类源码
   或 search_in_sources(file, query)               → 跨全部类定位关键字（行号+文本）
   或 save_all_sources(file, output_dir)           → 批量导出 .java
```

**关键顺序约束**：`decompile_file` 的 `entry` 必须来自 `list_classes` 的 `classes`（不要猜路径、不要带前导空格）。

### 返回结构约定

- 正常结果在 `result.content[0].text`。`list_classes`/`search_in_sources`/`save_all_sources` 的 text 是 **JSON 字符串**，需二次 parse；`decompile_file` 的 text 就是源码本身。
- 反编译产物每行带 `/* NN */` 行号前缀；`search_in_sources` 返回的 `text` 已剥掉该前缀（匹配时也忽略）。
- **工具级错误返回 `result.isError=true` 的文本内容**（不是 JSON-RPC 协议错误），AI 能读到提示并纠正。常见：`File does not exist: ...`、`Entry not found: '...'. Use list_classes to get exact entry paths`、`query must not be empty`。

---

## Android APK/DEX

直接把 `.apk` 或 `.dex` 路径当 `file` 传给上面四个工具即可，**无需任何额外步骤**。无头层检测到 Dalvik 输入会先用内置 dex2jar 翻译成临时 class jar（多 dex 感知），再交给 JD-Core；转换结果按文件指纹缓存，重复调用不重复翻译。

> 坑：git-lfs 占位符 apk（文件头是 `<!DOCTYPE` 不是 `PK`/`504b`）不是有效包，会优雅返回 `isError`；真机测试前先筛 `head -c2 == 504b`。

---

## 排错速查

| 现象 | 原因 / 处理 |
|------|------------|
| 调用工具报找不到 server `jdgui` | 插件未安装成功或未重启会话；`/plugin list` 确认，重启会话 |
| MCP 启动失败 | PATH 上无 `java`；装一个 JRE 8+ |
| `decompile_file` 返回 `Entry not found` | entry 路径错/带空格；先 `list_classes` 取 `classes` 里的确切路径 |
| `search_in_sources` 返回 `query must not be empty` | query 传了空串 |
| 打开 apk 报 `No Dalvik classes found` | 不是有效 apk/dex（可能是 git-lfs 占位符）；检查文件头是否 `PK` |
| 需要 GUI/截图 | 用有头模式（见 headed-guide.md），需 JDK 11 + X/Xvfb，手动启动 |

---

## 从源码自行构建（可选，开发者）

插件已捆绑现成 jar，无需构建。若要改代码后重打包：

```bash
# 必须 JDK 11（gradle wrapper 5.2.1 不兼容 JDK 21）
JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64 ./gradlew :mcp:jar --offline -q
cp mcp/build/libs/jd-gui-mcp-1.6.6.jar lib/jd-gui-mcp-1.6.6.jar   # 同步到插件捆绑目录
```

---

## 关键文件

- 捆绑产物：`lib/jd-gui-mcp-1.6.6.jar`（主类 `org.jd.gui.mcp.McpServer`，`--mode headless|headed`）
- MCP 注册：`.mcp.json`（`${CLAUDE_PLUGIN_ROOT}/lib/jd-gui-mcp-1.6.6.jar --mode headless`）
- 插件清单：`.claude-plugin/plugin.json`；市场清单：`.claude-plugin/marketplace.json`
- 无头核心源码：`mcp/src/main/java/org/jd/gui/mcp/headless/`（`Decompiler.java`、`DexConverter.java`、`HeadlessApi.java`）
- 有头操作手册：`mcp/docs/headed-guide.md`；MCP 子项目说明：`mcp/README.md`
