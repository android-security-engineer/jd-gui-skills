/*
 * Copyright (c) 2008-2019 Emmanuel Dupuy.
 * This project is distributed under the GPLv3 license.
 * This is a Copyleft license that gives you the right to use,
 * copy and modify the code freely for non-commercial purposes.
 */

package org.jd.gui.mcp.tools;

import org.jd.gui.mcp.headed.HeadedSession;
import org.jd.gui.mcp.headless.Decompiler;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Tools registered in headed mode. They drive the running JD-GUI window via
 * {@link HeadedSession} and return screenshots (as base64 PNG image content)
 * alongside text, so the model can see the UI change as it acts.
 *
 * <p>For pure data operations (save all sources), the headless data layer is
 * reused so the GUI never blocks on a file-chooser dialog.</p>
 */
public class HeadedTools {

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

        tools.add(new Tool() {
            @Override public String name() { return "gui_open_file"; }
            @Override public String description() {
                return "Open a jar/apk/class/war/... in the running JD-GUI window (as if the user used File > Open) " +
                       "and return a screenshot of the resulting interface.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"file\":{\"type\":\"string\",\"description\":\"Path to the file to open\"}" +
                       "},\"required\":[\"file\"]}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                HeadedSession s = sessionSupplier.get();
                String file = HeadlessTools.str(args.get("file"));
                s.openFile(file);
                return screenshotResult(s, "Opened " + file);
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "gui_screenshot"; }
            @Override public String description() {
                return "Capture a screenshot of the current JD-GUI main window.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{}}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                HeadedSession s = sessionSupplier.get();
                return screenshotResult(s, "Current state");
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "gui_get_current_source"; }
            @Override public String description() {
                return "Return the decompiled Java source text currently displayed in the active tab " +
                       "(more accurate than reading a screenshot).";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{}}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                HeadedSession s = sessionSupplier.get();
                String text = s.getCurrentPageText();
                if (text == null) text = "// No source page is currently active //";
                return HeadlessTools.textResult(text);
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "gui_open_class"; }
            @Override public String description() {
                return "Open a specific class in the running JD-GUI window (as if double-clicking it in the tree) " +
                       "and return a screenshot. The UI changes: the class's source appears in a new/active tab. " +
                       "Use after gui_open_file to browse a class's decompiled source in the real interface. " +
                       "Pair with gui_get_current_source to read the exact text shown.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"file\":{\"type\":\"string\",\"description\":\"Path to the container currently opened in the GUI (jar/apk/war/dir)\"}," +
                       "\"entry\":{\"type\":\"string\",\"description\":\"Entry path of the class to open, e.g. com/example/Foo.class (from gui_list_classes)\"}" +
                       "},\"required\":[\"file\",\"entry\"]}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                HeadedSession s = sessionSupplier.get();
                String file = HeadlessTools.str(args.get("file"));
                String entry = HeadlessTools.str(args.get("entry"));
                String uri = s.openClass(file, entry);
                if (uri == null) {
                    Map<String, Object> res = HeadlessTools.textResult("Entry not found: " + entry
                            + ". Use gui_list_classes to get exact entry paths (e.g. com/example/Foo.class).");
                    res.put("isError", true);
                    return res;
                }
                // Confirm the tab really opened, so the agent doesn't have to guess from the screenshot.
                int tabs = s.getTabCount();
                String note = "Opened " + entry + " (uri=" + uri + ", tabs now=" + tabs + "). "
                        + "Use gui_get_current_source to read its source.";
                return screenshotResult(s, note);
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "gui_save_all_sources"; }
            @Override public String description() {
                return "Decompile every class of the currently opened container and write .java files into a " +
                       "directory. Uses the headless data layer so no file-chooser dialog blocks the GUI.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"file\":{\"type\":\"string\",\"description\":\"Path to the container currently opened (or to open)\"}," +
                       "\"output_dir\":{\"type\":\"string\",\"description\":\"Directory to write .java files into\"}" +
                       "},\"required\":[\"file\",\"output_dir\"]}";
            }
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
        });

        tools.add(new Tool() {
            @Override public String name() { return "gui_list_classes"; }
            @Override public String description() {
                return "List all .class entries (and resources) in a container, using the headless data layer. " +
                       "Convenient for picking a class before opening it in the GUI.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"file\":{\"type\":\"string\",\"description\":\"Path to the container file\"}" +
                       "},\"required\":[\"file\"]}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                String file = HeadlessTools.str(args.get("file"));
                List<String> classes = sharedDecompiler.listClasses(file);
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("file", file);
                res.put("class_count", classes.size());
                res.put("classes", classes);
                return res;
            }
        });

        // --- extended GUI operations: every manual action exposed to the AI --- //

        tools.add(new Tool() {
            @Override public String name() { return "gui_close_tab"; }
            @Override public String description() {
                return "Close the currently active tab (File > Close). Returns a screenshot of the window after closing.";
            }
            @Override public String inputSchema() { return "{\"type\":\"object\",\"properties\":{}}"; }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                HeadedSession s = sessionSupplier.get();
                boolean done = s.closeCurrentTab();
                return screenshotResult(s, done ? "Closed current tab" : "No tab to close");
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "gui_list_tabs"; }
            @Override public String description() {
                return "List the titles of all currently open tabs, with their 0-based index, so you can pick one for gui_select_tab.";
            }
            @Override public String inputSchema() { return "{\"type\":\"object\",\"properties\":{}}"; }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                HeadedSession s = sessionSupplier.get();
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("tab_count", s.getTabCount());
                res.put("tabs", s.getTabTitles());
                return res;
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "gui_select_tab"; }
            @Override public String description() {
                return "Switch to the tab at the given 0-based index (like clicking that tab). " +
                       "Use gui_list_tabs first to see indices and titles. Returns a screenshot of the now-active tab.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"index\":{\"type\":\"integer\",\"description\":\"0-based tab index to activate\"}" +
                       "},\"required\":[\"index\"]}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                HeadedSession s = sessionSupplier.get();
                int idx = Integer.parseInt(HeadlessTools.str(args.get("index")));
                boolean done = s.selectTab(idx);
                return screenshotResult(s, done ? "Selected tab " + idx : "Invalid tab index " + idx + " (count=" + s.getTabCount() + ")");
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "gui_find"; }
            @Override public String description() {
                return "Find text in the currently active source page (Edit > Find): shows the find bar, highlights matches, " +
                       "and jumps to the next/previous occurrence. Requires a class tab to be open (use gui_open_class first). " +
                       "Returns a screenshot showing the highlight/cursor position.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"text\":{\"type\":\"string\",\"description\":\"Substring to search for\"}," +
                       "\"case_sensitive\":{\"type\":\"boolean\",\"description\":\"Default false\"}," +
                       "\"direction\":{\"type\":\"string\",\"enum\":[\"next\",\"prev\"],\"description\":\"Default next\"}" +
                       "},\"required\":[\"text\"]}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                HeadedSession s = sessionSupplier.get();
                String text = HeadlessTools.str(args.get("text"));
                boolean cs = Boolean.parseBoolean(String.valueOf(args.getOrDefault("case_sensitive", "false")));
                boolean forward = !"prev".equals(args.get("direction"));
                boolean done = s.findInPage(text, cs, forward);
                return screenshotResult(s, done ? "Find: " + text : "No searchable source page open");
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "gui_go_to_line"; }
            @Override public String description() {
                return "Jump to a line number in the currently active source page (Navigation > Go to Line). " +
                       "Requires a class tab open. Returns a screenshot scrolled to that line.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"line\":{\"type\":\"integer\",\"description\":\"1-based line number to jump to\"}" +
                       "},\"required\":[\"line\"]}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                HeadedSession s = sessionSupplier.get();
                int line = Integer.parseInt(HeadlessTools.str(args.get("line")));
                boolean done = s.goToLine(line);
                return screenshotResult(s, done ? "Jumped to line " + line : "No navigable source page open");
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "gui_open_type"; }
            @Override public String description() {
                return "Open a type by name via the real GUI dialog (Navigation > Open Type): triggers the menu, fills the " +
                       "class name in the dialog, confirms. The matching class opens in a new tab. Depends on the jar's " +
                       "index being ready; for large jars this may take a moment after gui_open_file. Returns a screenshot.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"name\":{\"type\":\"string\",\"description\":\"Type name, e.g. GenericContainer or org/jd/gui/model/container/GenericContainer\"}" +
                       "},\"required\":[\"name\"]}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                HeadedSession s = sessionSupplier.get();
                String name = HeadlessTools.str(args.get("name"));
                boolean done = s.triggerDialogAction("Navigation", "Open Type...", "Open Type", name, new String[]{"Open"});
                return screenshotResult(s, done ? "Open Type: " + name : "Open Type dialog failed (index not ready?)");
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "gui_search"; }
            @Override public String description() {
                return "Search in constant pools via the real GUI dialog (Search > Search): triggers the menu, fills the query, " +
                       "confirms. Matching locations open in a result view. Depends on the jar's index being ready. " +
                       "Returns a screenshot. (For plain substring search across decompiled sources, the headless " +
                       "search_in_sources tool is faster and does not need the index.)";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"query\":{\"type\":\"string\",\"description\":\"String to search for in constant pools\"}" +
                       "},\"required\":[\"query\"]}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                HeadedSession s = sessionSupplier.get();
                String q = HeadlessTools.str(args.get("query"));
                boolean done = s.triggerDialogAction("Search", "Search...", "Search", q, new String[]{"Open"});
                return screenshotResult(s, done ? "Search: " + q : "Search dialog failed (no results / index not ready?)");
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "gui_copy"; }
            @Override public String description() {
                return "Copy the current text selection to the clipboard (Edit > Copy). Requires a source tab open. " +
                       "Returns a screenshot (clipboard content is not echoed back).";
            }
            @Override public String inputSchema() { return "{\"type\":\"object\",\"properties\":{}}"; }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                HeadedSession s = sessionSupplier.get();
                boolean done = s.copySelection();
                return screenshotResult(s, done ? "Copied selection" : "No copyable source page open");
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "gui_select_all"; }
            @Override public String description() {
                return "Select all text in the current source page (Edit > Select All). Useful before gui_copy to grab full source. " +
                       "Returns a screenshot showing the selection.";
            }
            @Override public String inputSchema() { return "{\"type\":\"object\",\"properties\":{}}"; }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                HeadedSession s = sessionSupplier.get();
                boolean done = s.selectAll();
                return screenshotResult(s, done ? "Selected all" : "No selectable source page open");
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "gui_navigate"; }
            @Override public String description() {
                return "Move through navigation history forward or backward (Navigation > Forward / Back), like the browser-style " +
                       "back/forward arrows. Opens the previously viewed class. Returns a screenshot of the now-active page.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"direction\":{\"type\":\"string\",\"enum\":[\"forward\",\"back\"],\"description\":\"Which way to go\"}" +
                       "},\"required\":[\"direction\"]}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                HeadedSession s = sessionSupplier.get();
                String dir = HeadlessTools.str(args.get("direction"));
                boolean done = s.navigateHistory("forward".equals(dir));
                return screenshotResult(s, done ? "Navigated " + dir : "No " + dir + " history available");
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "gui_trigger_menu"; }
            @Override public String description() {
                return "Trigger any menu item by its menu name and item text (e.g. menu=\"Help\", item=\"About...\"). " +
                       "This is the catch-all for menu actions without a dedicated tool (Exit, Preferences, About, ...). " +
                       "Returns a screenshot of the resulting state. Note: some items open non-modal dialogs that stay open — " +
                       "use a dedicated tool instead when one exists.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"menu\":{\"type\":\"string\",\"description\":\"Menu name, e.g. File, Edit, Navigation, Search, Help\"}," +
                       "\"item\":{\"type\":\"string\",\"description\":\"Item text exactly as shown, e.g. 'About...', 'Preferences...', 'Exit'\"}" +
                       "},\"required\":[\"menu\",\"item\"]}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                HeadedSession s = sessionSupplier.get();
                String menu = HeadlessTools.str(args.get("menu"));
                String item = HeadlessTools.str(args.get("item"));
                boolean done = s.triggerMenu(menu, item);
                return screenshotResult(s, done ? "Triggered " + menu + " > " + item : "Menu item not found: " + menu + " > " + item);
            }
        });

        return tools;
    }

    /** Build an MCP result with one image content block (base64 PNG) plus a short text note. */
    protected static Map<String, Object> screenshotResult(HeadedSession session, String note) {
        byte[] png = session.captureMainFrame();
        List<Object> content = new ArrayList<>();
        if (png != null) {
            Map<String, Object> img = new LinkedHashMap<>();
            img.put("type", "image");
            img.put("data", Base64.getEncoder().encodeToString(png));
            img.put("mimeType", "image/png");
            content.add(img);
        }
        Map<String, Object> text = new LinkedHashMap<>();
        text.put("type", "text");
        text.put("text", png == null ? (note + " (no frame captured)") : note);
        content.add(text);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("content", content);
        res.put("isError", false);
        return res;
    }
}
