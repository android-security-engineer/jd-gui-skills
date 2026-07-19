/*
 * Copyright (c) 2008-2019 Emmanuel Dupuy.
 * This project is distributed under the GPLv3 license.
 * This is a Copyleft license that gives you the right to use,
 * copy and modify the code freely for non-commercial purposes.
 */

package org.jd.gui.mcp.tools;

import org.jd.gui.mcp.headless.Decompiler;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tools registered in headless mode. Each tool delegates to {@link Decompiler},
 * which in turn reuses JD-GUI's SPI (no GUI, no X display required).
 */
public class HeadlessTools {

    /** Build the full set of headless tools bound to one Decompiler instance. */
    public static List<Tool> create(Decompiler decompiler) {
        List<Tool> tools = new ArrayList<>();

        tools.add(new Tool() {
            @Override public String name() { return "list_classes"; }
            @Override public String description() {
                return "List all entries (classes and other resources) inside a jar/apk/war/ear/dir. " +
                       "Returns a flat 'classes' list of clean .class paths that can be passed verbatim as " +
                       "decompile_file's 'entry', plus a structured 'entries' list ({path,dir,size}). " +
                       "Paths have no leading spaces or decoration and round-trip directly.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"file\":{\"type\":\"string\",\"description\":\"Path to the container file (jar/apk/war/ear/dir/class)\"}" +
                       "},\"required\":[\"file\"]}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                String file = str(args.get("file"));
                List<Map<String, Object>> entries = decompiler.listEntriesStructured(file);
                List<String> classes = new ArrayList<>();
                for (Map<String, Object> e : entries) {
                    Object dir = e.get("dir");
                    Object path = e.get("path");
                    if (Boolean.FALSE.equals(dir) && path instanceof String && ((String) path).endsWith(".class")) {
                        classes.add((String) path);
                    }
                }
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("file", file);
                res.put("entry_count", entries.size());
                res.put("class_count", classes.size());
                res.put("classes", classes);
                res.put("entries", entries);
                return res;
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "decompile_file"; }
            @Override public String description() {
                return "Decompile a .class entry (or the first top-level class if entry is omitted) " +
                       "from a container and return the reconstructed Java source code as text. " +
                       "The 'entry' value comes straight from list_classes' 'classes' or a search_in_sources match's 'path' — pass it verbatim.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"file\":{\"type\":\"string\",\"description\":\"Path to the container file\"}," +
                       "\"entry\":{\"type\":\"string\",\"description\":\"Optional .class entry path inside the container, e.g. com/example/Foo.class. If omitted, the first top-level class is decompiled.\"}" +
                       "},\"required\":[\"file\"]}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                String file = str(args.get("file"));
                Object entry = args.get("entry");
                String src = decompiler.decompileEntry(file, entry == null ? null : entry.toString());
                return textResult(src);
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "inspect"; }
            @Override public String description() {
                return "Quick overview of a container: its type, class count, file count, and top-level packages. " +
                       "Cheaper than list_classes for deciding what to do next with an unknown jar/apk. " +
                       "Returns container_type, class_count, top_level_packages, and a hint on which tool to call next.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"file\":{\"type\":\"string\",\"description\":\"Path to the container file (jar/apk/war/ear/dir/class)\"}" +
                       "},\"required\":[\"file\"]}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                String file = str(args.get("file"));
                return decompiler.inspect(file);
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "save_all_sources"; }
            @Override public String description() {
                return "Decompile every class in a container and write the .java sources into a directory " +
                       "(mirrors the GUI 'Save All Sources' action). Returns the list of written file paths.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"file\":{\"type\":\"string\",\"description\":\"Path to the container file\"}," +
                       "\"output_dir\":{\"type\":\"string\",\"description\":\"Directory to write decompiled .java files into (created if missing)\"}" +
                       "},\"required\":[\"file\",\"output_dir\"]}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                String file = str(args.get("file"));
                String out = str(args.get("output_dir"));
                List<String> written = decompiler.saveAllSources(file, out);
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("file", file);
                res.put("output_dir", out);
                res.put("written_count", written.size());
                res.put("written", written);
                return res;
            }
        });

        tools.add(new Tool() {
            @Override public String name() { return "search_in_sources"; }
            @Override public String description() {
                return "Grep across the decompiled sources of every class in a container. Returns per-line " +
                       "matches ({path,line,text}) plus the list of files that matched. Case-insensitive by " +
                       "default. Use this to locate where a string/method/field is used. " +
                       "Optionally narrow to one package/class with entry_filter (e.g. 'org/apache/kafka/') " +
                       "to skip decompiling the whole jar — faster and less noisy on large containers.";
            }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{" +
                       "\"file\":{\"type\":\"string\",\"description\":\"Path to the container file\"}," +
                       "\"query\":{\"type\":\"string\",\"description\":\"Substring to search for in decompiled sources\"}," +
                       "\"case_sensitive\":{\"type\":\"boolean\",\"description\":\"Match case-sensitively (default false)\"}," +
                       "\"entry_filter\":{\"type\":\"string\",\"description\":\"Optional path prefix to restrict the search, e.g. 'com/example/' (a package) or 'com/example/Foo.class' (a single class). Empty = whole container.\"}," +
                       "\"max_results\":{\"type\":\"integer\",\"description\":\"Cap on returned match records (default 200); files are always fully counted\"}" +
                       "},\"required\":[\"file\",\"query\"]}";
            }
            @Override public Object execute(Map<String, Object> args) throws Exception {
                String file = str(args.get("file"));
                String query = str(args.get("query"));
                boolean caseSensitive = Boolean.TRUE.equals(args.get("case_sensitive"));
                int maxResults = intArg(args.get("max_results"), 200);
                Object filter = args.get("entry_filter");
                String entryFilter = (filter == null) ? null : filter.toString();
                return decompiler.searchLines(file, query, caseSensitive, maxResults, entryFilter);
            }
        });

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
    }

    // --- helpers --- //

    static String str(Object o) {
        if (o == null) throw new IllegalArgumentException("missing required argument");
        return o.toString();
    }

    /** Coerce a JSON number (Integer/Long/Double) or numeric string to int, else return def. */
    static int intArg(Object o, int def) {
        if (o == null) return def;
        if (o instanceof Number) return ((Number) o).intValue();
        try { return Integer.parseInt(o.toString().trim()); }
        catch (NumberFormatException e) { return def; }
    }

    /** Wrap a text payload as an MCP text content result. */
    static Map<String, Object> textResult(String text) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("type", "text");
        content.put("text", text);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("content", java.util.Collections.singletonList(content));
        return res;
    }
}
