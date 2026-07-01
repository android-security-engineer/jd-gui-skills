# GUI 模式自动化完整闭环

本文档说明如何用有头（headed）模式让 AI **全自动驱动 JD-GUI 界面**完成从启动到退出的完整操作。每个操作都有对应工具，覆盖人工在界面里能做的全部动作。

> 主 SKILL 只讲无头主线；GUI 是需要视觉上下文时的进阶用法。无头 vs 有头选择见主 SKILL「怎么选模式」。

---

## 一、环境准备（首次必做）

有头模式需要 GUI 环境 + 带 headful AWT 原生库的 JDK。

```bash
# 1) Xvfb 提供虚拟显示（无显示器环境）；nvidia 环境加 -extension GLX 防 EGL 崩溃
setsid Xvfb :99 -screen 0 1280x900x24 -nolisten tcp -extension GLX >/tmp/xvfb.log 2>&1 </dev/null &

# 2) 必须用 JDK 11（本机默认 java 常是 JDK21 无头版，缺 libawt_xawt.so → HeadlessException）
export DISPLAY=:99
export JAVA=/usr/lib/jvm/java-11-openjdk-amd64/bin/java
```

> 已通过插件安装的 `jdgui` MCP server 是**无头**的。有头模式需手动启动一个独立 server 进程（见下），它和插件的无头 server 互不干扰。

## 二、启动 GUI server

```bash
DISPLAY=:99 /usr/lib/jvm/java-11-openjdk-amd64/bin/java -jar lib/jd-gui-mcp-1.6.6.jar --mode headed
```

启动后是一个 stdio JSON-RPC server，AI 通过 17 个 `gui_*` 工具操作界面。**进程是常驻的**——发完请求后不要用 timeout 杀，让 server 自然读 stdin。

## 三、17 个 GUI 工具速查

| 类别 | 工具 | 作用 |
|------|------|------|
| 打开浏览 | `gui_open_file` `gui_list_classes` `gui_open_class` | 打开 jar→列类→在界面里打开某类（出现源码标签页） |
| 读取 | `gui_screenshot` `gui_get_current_source` | 截图 / 读当前标签页源码文本（定位代码优先用后者） |
| 标签页 | `gui_list_tabs` `gui_select_tab` `gui_close_tab` | 列/切/关类标签页 |
| 源码内 | `gui_find` `gui_go_to_line` `gui_select_all` `gui_copy` | 查找高亮/跳行/全选/复制（需先有打开的类） |
| 导航 | `gui_navigate` | 浏览器式前进/后退 |
| 对话框 | `gui_open_type` `gui_search` | 按类名/常量池搜索打开（依赖索引就绪，大 jar 等几秒） |
| 导出 | `gui_save_all_sources` | 导出全部源码到目录 |
| 兜底 | `gui_trigger_menu` | 任意菜单项，如 `File>Exit` `Help>About...` |

完整每工具的参数与界面结构见 [`headed-guide.md`](../../../mcp/docs/headed-guide.md)。

## 四、完整闭环工作流（启动→打开→搜索→读源码→退出）

```
1. gui_open_file(file=<jar>)                        → 界面出现树
2. gui_list_classes(file=<jar>)                     → 拿 classes 列表，挑目标类
3. gui_open_class(file=<jar>, entry=<classes里的路径>)  → 源码在新标签页，返回确认(uri+tab数)
4. gui_get_current_source()                         → 读反编译源码文本（精确）
   可选: gui_find(text="keyword", direction="next") → 高亮并跳到匹配
        gui_go_to_line(line=120)                    → 精确跳行
5. （看多个类）gui_open_class(另一个) → gui_list_tabs → gui_select_tab(idx) 切换
   gui_navigate(direction="back")                   → 回到上一个看过的类
6. gui_close_tab()                                  → 关闭当前标签页
7. gui_trigger_menu(menu="File", item="Exit")       → 退出（见下）
```

**顺序约束（必读）**：
1. 必须先 `gui_open_file` 再 `gui_open_class`——controller 没加载容器时 openURI 不会建标签页。
2. `gui_find`/`gui_go_to_line`/`gui_select_all`/`gui_copy` 需当前有打开的类标签页。
3. `gui_select_tab` 的 index 来自 `gui_list_tabs`，范围 `[0, tab_count-1]`。
4. `gui_open_class` 的 entry 必须来自 `gui_list_classes`（不要猜路径）。
5. `gui_open_type`/`gui_search` 依赖索引就绪，大 jar 打开后等几秒；失败可重试或退回 `gui_list_classes`+`gui_open_class`。

## 五、自动化退出

JD-GUI 的 `File>Exit` 走 `System.exit(0)`——**触发后整个 MCP server 进程干净退出（exit code 0）**，后续请求无响应。这是预期行为（用完即退），不是崩溃。

```
gui_trigger_menu(menu="File", item="Exit")
```

- 调用后该工具本身可能不返回响应（进程在 EDT 里同步退出），AI 应视为"已退出"。
- 若只想关当前类、保留 server：用 `gui_close_tab`（关标签页），不要用 Exit。
- 要彻底结束 GUI 会话：`File>Exit`，或直接终止 server 进程。

## 六、返回结构约定

- 每个操作工具返回 `[image(base64 PNG截图), text(note)]` 两个 content。note 含操作确认信息（如 `Opened org/.../Foo.class (uri=..., tabs now=1)`），AI 据此确认操作生效。
- `gui_get_current_source` 只返回 text（源码本身），比从截图 OCR 准确得多——定位代码、验证打开的类时优先用它。
- 工具级错误返回 `isError:true` 文本（如 `Entry not found: ... Use gui_list_classes ...`），AI 可读提示纠正。

## 七、排错

| 现象 | 处理 |
|------|------|
| `HeadlessException` | 用了 JDK21 无头版；改 JDK 11 + 有 DISPLAY |
| `gui_open_class` 返回 isError 但 tab 没建 | 漏了先 `gui_open_file`；或 entry 路径错（用 `gui_list_classes` 查） |
| `gui_get_current_source` 返回 "No source page is currently active" | 只 open 了 jar 没打开类；先 `gui_open_class` |
| `gui_select_tab` "Invalid tab index" | index 越界；`gui_list_tabs` 看实际 count |
| `gui_open_type`/`gui_search` 失败 | 索引未就绪；等几秒重试，或用 `gui_open_class` 替代 |
| 截图空白/纯灰 | 窗口未渲染好；确认 open_file 成功后稍等再 screenshot |
| Exit 后无响应 | 预期（进程已退出）；非崩溃 |
