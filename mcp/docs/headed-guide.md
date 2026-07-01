# JD-GUI 有头模式 · AI 操作手册

本手册供 AI agent 在有头模式（`--mode headed`）下驱动 JD-GUI 界面时参考。有头模式启动并复用 JD-GUI 已有的 Swing 窗口——**所有操作都作用于同一个真实界面**，每步界面都会变化并回传截图。AI 应像人在界面上操作一样：先看，再做，做完再看变化。

> 前置：有头模式需要 X 显示器 **且需带 headful AWT 原生库的 JDK**。
> - 本机默认 `java` 是 **JDK 21 无头版**（缺 `libawt_xawt.so`，`isHeadless` 恒 true → `HeadlessException`）。有头模式必须用 **JDK 11**：`/usr/lib/jvm/java-11-openjdk-amd64/bin/java`。
> - 无显示器环境用 Xvfb；若 Xvfb 因 nvidia EGL 崩溃（signal 6），加 `-extension GLX` 禁用 GLX。用 `setsid`/`nohup` 启动，避免随父 shell 退出被杀。
> ```bash
> setsid Xvfb :99 -screen 0 1280x900x24 -nolisten tcp -extension GLX >/tmp/xvfb.log 2>&1 </dev/null &
> DISPLAY=:99 /usr/lib/jvm/java-11-openjdk-amd64/bin/java -jar jd-gui-mcp-1.6.6.jar --mode headed
> ```

---

## 一、界面结构

JD-GUI 窗口由以下部分组成（截图里你能看到它们随操作变化）：

| 区域 | 说明 |
|------|------|
| 菜单栏 | File / Edit / Navigation / Search / Help 五个菜单，下方有图标工具栏 |
| 左侧树视图 | 打开 jar 后，按包结构展示所有类与资源，可展开/折叠 |
| 右侧标签页面板 | 每打开一个类，就出现一个标签页，显示反编译源码（带语法高亮） |
| 查找栏 | 触发 Find 后出现在源码区上方，输入文本即高亮/跳转匹配 |
| 标题栏 | 显示当前标签页对应的类名 |

### 菜单项清单（人工可做的全部操作）

```
File        Open File... (Ctrl+O) · Close (Ctrl+W) · Save (Ctrl+S) · Save All Sources (Ctrl+Alt+S) · Recent Files · Exit (Alt+X)
Edit        Copy (Ctrl+C) · Paste Log (Ctrl+V) · Select all (Ctrl+A) · Find... (Ctrl+F)
Navigation  Open Type... (Ctrl+T) · Open Type Hierarchy... (Ctrl+H) · Go to Line... (Ctrl+L) · Back (Alt+←) · Forward (Alt+→)
Search      Search... (Ctrl+Shift+S)
Help        Preferences... (Ctrl+Shift+P) · About... (F1)
```

**每一个上面的操作都有对应的 MCP 工具**（见下表）。能手动做的，AI 都能做。

---

## 二、工具清单（按用途分组）

### 打开与浏览
| 工具 | 何时用 |
|------|--------|
| `gui_open_file` | 打开一个 jar/apk/war/dir/class 文件，界面出现树视图。**通常是第一步。** |
| `gui_list_classes` | 用无头数据层快速列出容器内全部类 entry 路径（不依赖 GUI 树展开，比逐个展开树快得多）。挑好要看的类后传给 `gui_open_class`。 |
| `gui_open_class` | 在界面里打开某个类（等价于树里双击该类），源码出现在新标签页。参数 `file` + `entry`（entry 来自 `gui_list_classes`）。 |

### 读取界面内容
| 工具 | 何时用 |
|------|--------|
| `gui_screenshot` | 截当前主窗口，用于"看一眼界面现在什么样"。每个操作工具也会顺带返回截图。 |
| `gui_get_current_source` | 返回当前标签页显示的反编译源码**文本**。比读截图准得多——定位代码、验证打开的类是否正确时优先用它。 |

### 标签页管理
| 工具 | 何时用 |
|------|--------|
| `gui_list_tabs` | 列出当前所有打开的标签页标题及 0-based 索引。 |
| `gui_select_tab` | 按 index 切换到某个标签页（等价于点那个 tab）。 |
| `gui_close_tab` | 关闭当前标签页（File > Close）。 |

### 源码内操作（需先有打开的类标签页）
| 工具 | 何时用 |
|------|--------|
| `gui_find` | 在当前源码里查找子串：高亮匹配 + 跳到下一个/上一个。参数 `text`、可选 `case_sensitive`、`direction`(next/prev)。 |
| `gui_go_to_line` | 跳到指定行号，界面滚动到该行。参数 `line`（1-based）。 |
| `gui_select_all` | 全选当前源码（配合 `gui_copy` 拿走完整源码）。 |
| `gui_copy` | 把当前选区复制到剪贴板（剪贴板内容不会回传，需配合 `gui_get_current_source` 取文本）。 |

### 导航
| 工具 | 何时用 |
|------|--------|
| `gui_navigate` | 浏览器式前进/后退，回到之前看过的类。参数 `direction`(forward/back)。 |

### 通过对话框触发的搜索（依赖 jar 索引就绪）
| 工具 | 何时用 |
|------|--------|
| `gui_open_type` | 按类名打开类型（Navigation > Open Type）：触发真实对话框→填类名→自动选中首个匹配→确认打开。打开大 jar 后索引需要几秒到几十秒就绪，未就绪会返回失败提示，稍后重试。 |
| `gui_search` | 在常量池里搜索（Search > Search）：触发真实对话框→填关键词→自动选中首个匹配结果→点 Open 打开。**默认按类别 = Type（类型），与对话框默认勾选一致**，因此对**类型名**匹配最佳；要检索方法/字段/字符串常量，人工需在对话框勾选对应类别（当前工具走默认类别）。若只想在反编译源码里按子串检索，用无头模式的 `search_in_sources` 更直接。 |

### 兜底
| 工具 | 何时用 |
|------|--------|
| `gui_trigger_menu` | 任何没有专用工具的菜单项，按 `menu`+`item` 文本触发，如 `Help>About...`、`Help>Preferences...`、`File>Exit`。 |

### 导出
| 工具 | 何时用 |
|------|--------|
| `gui_save_all_sources` | 把当前容器的全部类反编译导出为 .java 到目录（复用无头层，不弹文件对话框）。 |

---

## 三、典型操作流程

### 流程 A：打开 jar，浏览某个类的源码
```
1. gui_open_file(file=<jar>)              → 界面出现树
2. gui_list_classes(file=<jar>)           → 拿到 entry 列表，挑一个
3. gui_open_class(file=<jar>, entry=<...>)→ 源码在新标签页打开
4. gui_get_current_source()               → 读取源码文本
```

### 流程 B：在源码里定位某段代码
```
1. （先完成流程 A，有类标签页打开）
2. gui_find(text="getConnection", direction="next")  → 高亮并跳到匹配
3. 反复 gui_find(..., direction="next") 翻下一个匹配
4. gui_go_to_line(line=120)                          → 精确跳到某行
5. gui_screenshot()                                  → 看上下文
```

### 流程 C：对照看多个类
```
1. gui_open_class(file=<jar>, entry="com/A.class")   → tab 0
2. gui_open_class(file=<jar>, entry="com/B.class")   → tab 1（当前）
3. gui_list_tabs()                                    → 确认索引
4. gui_select_tab(index=0)                            → 切回 A
5. gui_navigate(direction="back")                     → 也可用历史回到上一次看的类
```

### 流程 D：拿走完整源码
```
1. gui_open_class(...)                               → 打开类
2. gui_select_all()                                  → 全选
3. gui_copy()                                        → 复制到剪贴板
4. gui_get_current_source()                          → 直接拿文本（更可靠）
```

### 流程 E：按类名打开（不知 entry 路径时）
```
1. gui_open_file(file=<jar>)                         → 等索引就绪（大 jar 等 10s+）
2. gui_open_type(name="GenericContainer")            → 对话框填名→打开
   失败则：索引未就绪，sleep 后重试；或退回 gui_list_classes + gui_open_class
```

---

## 四、操作顺序约束（必读）

1. **必须先 `gui_open_file`**，再做打开类、查找、跳转等操作——否则界面没有内容，工具会返回 "No ... page open"。
2. **`gui_find` / `gui_go_to_line` / `gui_select_all` / `gui_copy` 需要当前有打开的类标签页**。这些工具作用于"当前激活的源码页"，没有页时返回 false 提示。
3. **`gui_select_tab` 的 index** 来自 `gui_list_tabs`，范围 `[0, tab_count-1]`，越界会返回失败。
4. **`gui_open_class` 的 entry** 必须是容器内真实存在的路径（如 `org/jd/gui/...Foo.class`），用 `gui_list_classes` 先查，不要猜。
5. **`gui_open_type` / `gui_search` 依赖索引就绪**：`gui_open_file` 后立即调用可能失败，大 jar 尤其明显。失败时等几秒重试，或改用 `gui_list_classes`+`gui_open_class`（不依赖索引）。

---

## 五、常见问题

| 现象 | 原因 | 处理 |
|------|------|------|
| `gui_get_current_source` 返回 "No source page is currently active" | 只 open 了 jar，还没打开任何类 | 先 `gui_open_class` |
| `gui_open_class` 返回 "Entry not found" | entry 路径不对 | `gui_list_classes` 查正确路径 |
| `gui_find` 返回 "No searchable source page open" | 当前没有源码标签页 | 先 `gui_open_class` |
| `gui_open_type` 返回 "dialog failed (index not ready?)" | jar 索引未就绪 | 等几秒重试，或改用 `gui_open_class` |
| `gui_search` 返回 "failed (no results / index not ready?)" | 索引未就绪，或关键词不是类型名（默认只搜 Type 类别） | 索引未就绪则稍后重试；若查方法/字段/字符串，改用无头 `search_in_sources` |
| 截图是空白/纯灰 | 窗口尚未渲染好或无内容 | 确认 `gui_open_file` 成功；稍等再 `gui_screenshot` |

---

## 六、截图使用提示

- **每个操作工具都返回一张截图**（base64 PNG）。截图反映操作后界面的真实状态。
- 对照截图确认操作生效：打开类后截图应出现源码；find 后截图应有高亮；go_to_line 后截图应滚动到该行。
- 但**读源码文本用 `gui_get_current_source`，不要从截图 OCR**——文本工具更准确。
- 截图在 Xvfb 下通过 `frame.paint()` 直接渲染组件树生成，不依赖窗口在前台，因此即使虚拟显示也能稳定捕获已打开的内容。

---

## 七、无头 vs 有头，怎么选

| 需求 | 用 |
|------|-----|
| 只想要源码文本/批量反编译/导出/子串检索，不需要看界面 | **无头** `--mode headless`（`list_classes`/`decompile_file`/`search_in_sources`/`save_all_sources`） |
| 需要像人一样在真实界面里探索、对照、定位、看界面变化 | **有头** `--mode headed`（本手册的工具） |

两种模式共用同一套 JD-Core 反编译引擎与 SPI，结果一致。有头模式适合"需要视觉上下文、需要逐步在界面里操作"的场景；无头模式适合"只要结果、批量、CI/无显示环境"。
