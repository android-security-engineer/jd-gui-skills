---
name: jd-gui-decompiler
description: 反编译 Java/Android 字节码查看源码。列出 jar/apk 内的类、反编译单个类为 Java 源码、跨全部反编译源码做行级关键字检索、把整包源码批量导出为 .java。支持 jar/war/ear/zip/目录/单个 .class 以及 Android .apk/.dex（内置 dex2jar 自动转换）。当需要看某个 jar/apk/war 里类的 Java 源码、在反编译结果里搜关键字、逆向分析 Android 包、或批量导出源码时使用。本插件已捆绑并自动注册无头 MCP server，无需图形环境即可直接调用；需要 GUI/截图时另有有头模式。
---

# JD-GUI 反编译器

把 JD-GUI 反编译器封装为 MCP server，让 AI 直接反编译 JVM/Android 字节码。本插件已捆绑**无头 MCP server** 并自动注册，安装后四个工具即可直接调用。

支持容器：`jar` / `war` / `ear` / `zip` / 目录 / 单个 `.class`，以及 Android **`.apk` / `.dex`**（内置 dex2jar 自动转换）。单 `.class` 会按其声明的 package 自动定位包根目录打开。

## 安装

```
/plugin marketplace add android-security-engineer/jd-gui-skills
/plugin install jd-gui-decompiler@jd-gui-marketplace
```

装完重启会话，MCP server `jdgui` 自动就绪。运行只需 PATH 上有 `java`（JRE 8+；无头模式不依赖 AWT）。

## 怎么选模式

| 需求 | 用 |
|------|-----|
| 只要源码文本 / 批量反编译 / 导出 / 子串检索，CI/容器/无显示器 | **无头**（插件自动注册的 `jdgui`） |
| 需要像人一样在真实 GUI 里探索、对照、看界面截图 | **有头**（手动启动，见下） |

## 无头模式（主线）

五个工具：

| 工具 | 参数 | 一句话 |
|------|------|--------|
| `inspect` | `file` | 轻量概览：容器类型、类数、顶层包（决定下一步用哪个工具，比 list_classes 快得多） |
| `list_classes` | `file` | 列出容器内全部类（返回 `classes`，可直接当 `entry`） |
| `decompile_file` | `file`, `entry?` | 反编译单个类为 Java 源码（entry 也可来自 search 命中的 `path`） |
| `search_in_sources` | `file`, `query`, `case_sensitive?`, `entry_filter?`, `max_results?` | 跨类行级检索；`entry_filter` 限定包/类前缀，大 jar 只扫相关部分 |
| `save_all_sources` | `file`, `output_dir` | 批量导出 .java 到目录 |

工作流：`inspect`（摸底）→ `list_classes` 或 `search_in_sources`（定位）→ `decompile_file`（读源码）。`entry` 来自 `list_classes` 的 `classes` 或 search 命中的 `path`，原样回传。

> 批量导出**若干**类（非全量）：对每个类调 `decompile_file` 拿文本后自行写盘；要全量用 `save_all_sources`。

APK/DEX 直接当 `file` 传，无需额外步骤。工具级错误返回 `isError:true` 文本（非协议错误），AI 可读提示纠正。

> **进阶**：返回结构细节、检索语义、Android 转换原理、错误分支一览 → [`references/headless-details.md`](references/headless-details.md)

## 有头模式（GUI 自动化）

需要视觉上下文时用。手动启动（需 JDK 11 + X/Xvfb）：

```bash
setsid Xvfb :99 -screen 0 1280x900x24 -nolisten tcp -extension GLX >/tmp/xvfb.log 2>&1 </dev/null &
DISPLAY=:99 /usr/lib/jvm/java-11-openjdk-amd64/bin/java -jar lib/jd-gui-mcp-1.6.6.jar --mode headed
```

17 个 `gui_*` 工具覆盖界面全部操作（打开类、读源码、查找、跳行、切标签、前进后退、退出等）。

> **完整闭环**：启动→打开 jar→搜索→读反编译→退出，100% 自动化流程 → [`references/gui-automation.md`](references/gui-automation.md)
> **每工具参数与界面结构** → [`../../mcp/docs/headed-guide.md`](../../mcp/docs/headed-guide.md)

## 排错速查

| 现象 | 处理 |
|------|------|
| 找不到 server `jdgui` | 插件未装好/未重启；`/plugin list` 确认后重启会话 |
| MCP 启动失败 | PATH 上无 `java`；装 JRE 8+ |
| `Entry not found` | entry 路径错；先 `list_classes` 取确切路径 |
| 有头 `HeadlessException` | 用了 JDK21 无头版；需 JDK 11 + DISPLAY |
| apk 报 `No Dalvik classes found` | 非有效包（可能是 git-lfs 占位符）；检查文件头是否 `PK` |

> 完整排错（含 GUI 各工具失败处理）→ 上方两份 references。

## 从源码构建（开发者，可选）

插件已捆绑现成 jar，无需构建。改代码后重打包：

```bash
JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64 ./gradlew :mcp:jar --offline -q
cp mcp/build/libs/jd-gui-mcp-1.6.6.jar lib/jd-gui-mcp-1.6.6.jar
```

## 关键文件

- 捆绑产物：`lib/jd-gui-mcp-1.6.6.jar`（主类 `org.jd.gui.mcp.McpServer`，`--mode headless|headed`）
- MCP 注册：`.mcp.json`；插件清单：`.claude-plugin/plugin.json`；市场清单：`.claude-plugin/marketplace.json`
- 源码：`mcp/src/main/java/org/jd/gui/mcp/`；有头手册：`mcp/docs/headed-guide.md`
