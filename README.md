# JD-GUI

JD-GUI, a standalone graphical utility that displays Java sources from CLASS files.

![](https://raw.githubusercontent.com/java-decompiler/jd-gui/master/src/website/img/jd-gui.png)

- Java Decompiler projects home page: [http://java-decompiler.github.io](http://java-decompiler.github.io)
- JD-GUI source code: [https://github.com/java-decompiler/jd-gui](https://github.com/java-decompiler/jd-gui)

## 🚀 作为 Claude Code 插件安装（一键复制）

本仓库是一个开箱即用的 Claude Code **Plugin + Marketplace**，捆绑了无头 JD-GUI MCP server（反编译 Java/Android 字节码）。在 Claude Code 里依次执行：

```
/plugin marketplace add android-security-engineer/jd-gui-skills
/plugin install jd-gui-decompiler@jd-gui-marketplace
```

装完重启会话，MCP server `jdgui` 自动注册，四个工具即可直接调用：`list_classes` / `decompile_file` / `search_in_sources` / `save_all_sources`（支持 jar/war/ear/dir/class 与 Android **.apk/.dex**）。运行只需 PATH 上有 `java`（JRE 8+）。

> 完整用法见 [`skills/jd-gui-decompiler/SKILL.md`](skills/jd-gui-decompiler/SKILL.md)；有头（GUI+截图）模式见 [`mcp/docs/headed-guide.md`](mcp/docs/headed-guide.md)。

## Description
JD-GUI is a standalone graphical utility that displays Java source codes of 
".class" files. You can browse the reconstructed source code with the JD-GUI
for instant access to methods and fields.

## How to build JD-GUI ?
```
> git clone https://github.com/java-decompiler/jd-gui.git
> cd jd-gui
> ./gradlew build 
```
generate :
- _"build/libs/jd-gui-x.y.z.jar"_
- _"build/libs/jd-gui-x.y.z-min.jar"_
- _"build/distributions/jd-gui-windows-x.y.z.zip"_
- _"build/distributions/jd-gui-osx-x.y.z.tar"_
- _"build/distributions/jd-gui-x.y.z.deb"_
- _"build/distributions/jd-gui-x.y.z.rpm"_

## How to launch JD-GUI ?
- Double-click on _"jd-gui-x.y.z.jar"_
- Double-click on _"jd-gui.exe"_ application from Windows
- Double-click on _"JD-GUI"_ application from Mac OSX
- Execute _"java -jar jd-gui-x.y.z.jar"_ or _"java -classpath jd-gui-x.y.z.jar org.jd.gui.App"_

## How to use JD-GUI ?
- Open a file with menu "File > Open File..."
- Open recent files with menu "File > Recent Files"
- Drag and drop files from your file explorer

## JD-GUI for AI (MCP server)
JD-GUI ships an MCP server that exposes the decompiler to AI agents (e.g. Claude Code),
in two modes that share the same engine:

- **headless** — no GUI / no X display. Batch decompile, search, export sources. Runs in CI and servers.
- **headed** — drives the existing JD-GUI Swing window (the UI changes as the agent acts) and returns screenshots.

See [`mcp/README.md`](mcp/README.md) for build, the tool list, Xvfb setup, and the `claude mcp add` command.

### 作为 Claude Code 插件安装

本仓库本身就是一个 Claude Code **Plugin + Marketplace**：仓库根含 [`.claude-plugin/plugin.json`](.claude-plugin/plugin.json)（插件清单）、[`.claude-plugin/marketplace.json`](.claude-plugin/marketplace.json)（市场清单），并**捆绑了预构建的无头 MCP server**（`lib/jd-gui-mcp-1.6.6.jar`），装完即用（运行只需 PATH 上有 `java`，JRE 8+ 即可）。

```
# 1) 添加市场（GitHub 或本地路径均可）
/plugin marketplace add android-security-engineer/jd-gui-skills
#   本地：/plugin marketplace add /path/to/jd-gui-skills

# 2) 安装插件（插件名@市场名）
/plugin install jd-gui-decompiler@jd-gui-marketplace
```

安装后重启会话，MCP server `jdgui` 自动注册，四个无头工具（`list_classes` / `decompile_file` / `search_in_sources` / `save_all_sources`）即可直接调用。完整用法见随插件分发的 Skill 文档 [`skills/jd-gui-decompiler/SKILL.md`](skills/jd-gui-decompiler/SKILL.md)。有头（GUI + 截图）模式需 JDK 11 + X/Xvfb，按 [`mcp/docs/headed-guide.md`](mcp/docs/headed-guide.md) 手动启动。

## How to extend JD-GUI ?
```
> ./gradlew idea 
```
generate Idea Intellij project
```
> ./gradlew eclipse
```
generate Eclipse project
```
> java -classpath jd-gui-x.y.z.jar;myextension1.jar;myextension2.jar org.jd.gui.App
```
launch JD-GUI with your extensions

## How to uninstall JD-GUI ?
- Java: Delete "jd-gui-x.y.z.jar" and "jd-gui.cfg".
- Mac OSX: Drag and drop "JD-GUI" application into the trash.
- Windows: Delete "jd-gui.exe" and "jd-gui.cfg".

## License
Released under the [GNU GPL v3](LICENSE).

## Donations
Did JD-GUI help you to solve a critical situation? Do you use JD-Eclipse daily? What about making a donation?

[![paypal](https://raw.githubusercontent.com/java-decompiler/jd-gui/master/src/website/img/btn_donate_euro.gif)](https://www.paypal.com/cgi-bin/webscr?cmd=_s-xclick&hosted_button_id=C88ZMVZ78RF22) [![paypal](https://raw.githubusercontent.com/java-decompiler/jd-gui/master/src/website/img/btn_donate_usd.gif)](https://www.paypal.com/cgi-bin/webscr?cmd=_s-xclick&hosted_button_id=CRMXT4Y4QLQGU)
