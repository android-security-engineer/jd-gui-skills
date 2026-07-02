/*
 * Copyright (c) 2008-2019 Emmanuel Dupuy.
 * This project is distributed under the GPLv3 license.
 * This is a Copyleft license that gives you the right to use,
 * copy and modify the code freely for non-commercial purposes.
 */

package org.jd.gui.mcp.headless;

import org.jd.gui.api.model.Container;
import org.jd.gui.spi.SourceSaver;
import org.jd.gui.util.exception.ExceptionUtil;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * High-level decompilation operations on top of {@link HeadlessApi}.
 *
 * <p>Reuses the existing {@link SourceSaver} chain (the same one the GUI uses for
 * "Save All Sources") rather than calling JD-Core directly, so every container type
 * (jar/war/ear/apk/dir/class) and every source-saver extension is supported for free.</p>
 */
public class Decompiler {

    protected final HeadlessApi api;

    public Decompiler(HeadlessApi api) {
        this.api = api;
    }

    /** Access the underlying headless API (for tools that need entry-level ops). */
    public HeadlessApi api() {
        return api;
    }

    /** Open a file and return its container; throws if it cannot be opened. */
    public Container open(String filePath) {
        File f = new File(filePath);
        if (!f.exists()) {
            throw new IllegalArgumentException("File does not exist: " + filePath);
        }
        // Android Dalvik input (.apk/.dex) is not JVM bytecode; translate it to a
        // temporary .class jar via dex2jar first, then open that jar transparently.
        if (DexConverter.isDex(f)) {
            try {
                f = DexConverter.toClassJar(f);
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalArgumentException("Failed to convert Android DEX '" + filePath
                        + "' to classes: " + e.getMessage(), e);
            }
        }
        Container c = api.openFile(f);
        if (c == null) {
            throw new IllegalArgumentException("Unsupported / unreadable container (expected jar/war/ear/apk/dex/zip/dir/class): " + filePath);
        }
        return c;
    }

    /**
     * List every entry under a container root as a structured record.
     *
     * <p>Each record has {@code path} (a clean path directly usable as the
     * {@code entry} argument of {@code decompile_file}), {@code dir} (whether it
     * is a directory) and, for files, {@code size}. Unlike the earlier
     * string-with-prefix form, the {@code path} round-trips without editing.</p>
     */
    public List<Map<String, Object>> listEntriesStructured(String filePath) {
        Container c = open(filePath);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Container.Entry e : api.collectEntries(c.getRoot())) {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("path", e.getPath());
            m.put("dir", e.isDirectory());
            if (!e.isDirectory()) m.put("size", e.length());
            out.add(m);
        }
        return out;
    }

    /** List only .class entry paths (clean, directly usable as decompile_file's entry). */
    public List<String> listClasses(String filePath) {
        Container c = open(filePath);
        List<String> paths = new ArrayList<>();
        for (Container.Entry e : api.collectEntries(c.getRoot())) {
            String p = e.getPath();
            if (!e.isDirectory() && p.endsWith(".class")) {
                paths.add(p);
            }
        }
        return paths;
    }

    /**
     * Decompile a single class entry to Java source by driving JD-Core directly.
     *
     * <p>Mirrors {@code ClassFileSourceSaverProvider.saveContent}: builds a
     * {@link org.jd.gui.util.decompiler.ContainerLoader} over the entry and a
     * {@link org.jd.gui.util.decompiler.LineNumberStringBuilderPrinter}, then calls
     * {@code ClassFileToJavaSourceDecompiler.decompile}. This is the same engine the
     * GUI uses; it works whether or not a -sources jar is available.</p>
     *
     * @param filePath     container file (jar/apk/dir ...)
     * @param entryPath    path of the .class entry inside the container (e.g.
     *                     "com/example/Foo.class"). If null, decompiles the first
     *                     top-level class found.
     */
    public String decompileEntry(String filePath, String entryPath) {
        Container c = open(filePath);
        Container.Entry target = null;
        for (Container.Entry e : api.collectEntries(c.getRoot())) {
            String p = e.getPath();
            if (entryPath == null) {
                if (!e.isDirectory() && p.endsWith(".class") && p.indexOf('$') == -1) {
                    target = e;
                    break;
                }
            } else if (p.equals(entryPath)) {
                target = e;
                break;
            }
        }
        if (target == null) {
            throw new IllegalArgumentException("Entry not found: '" + entryPath
                    + "'. Use list_classes to get exact entry paths (no leading spaces, e.g. com/example/Foo.class).");
        }
        return decompile(target, api.getPreferences());
    }

    /** Low-level: decompile one .class entry to source text using JD-Core. */
    public static String decompile(Container.Entry entry, Map<String, String> preferences) {
        boolean realign = boolPref(preferences, "ClassFileDecompilerPreferences.realignLineNumbers", true);
        boolean unicodeEscape = boolPref(preferences, "ClassFileDecompilerPreferences.escapeUnicodeCharacters", false);
        boolean showLineNumbers = boolPref(preferences, "ClassFileSaverPreferences.writeLineNumbers", true);

        org.jd.gui.util.decompiler.ContainerLoader loader = new org.jd.gui.util.decompiler.ContainerLoader(entry);
        org.jd.gui.util.decompiler.LineNumberStringBuilderPrinter printer = new org.jd.gui.util.decompiler.LineNumberStringBuilderPrinter();
        printer.setRealignmentLineNumber(realign);
        printer.setUnicodeEscape(unicodeEscape);
        printer.setShowLineNumbers(showLineNumbers);

        String entryPath = entry.getPath();
        String internalName = entryPath.substring(0, entryPath.length() - 6); // strip ".class"

        java.util.Map<String, Object> configuration = new java.util.HashMap<>();
        configuration.put("realignLineNumbers", realign);

        org.jd.core.v1.ClassFileToJavaSourceDecompiler decompiler = new org.jd.core.v1.ClassFileToJavaSourceDecompiler();
        try {
            decompiler.decompile(loader, printer, internalName, configuration);
        } catch (Throwable t) {
            return "// INTERNAL ERROR while decompiling " + entryPath + ": " + t + " //";
        }
        return printer.getStringBuffer().toString();
    }

    /**
     * Grep-like search across the decompiled sources of every class in a container.
     *
     * <p>Decompiles each {@code .class} entry and scans it line by line, returning
     * per-line matches ({@code path}, {@code line}, {@code text}) — far more
     * actionable for an AI than a bare list of file paths. The line-number
     * metadata prefix ({@code /* NN *}{@code /}) the decompiler prints is stripped
     * from the reported {@code text} and ignored when matching.</p>
     *
     * @param caseSensitive if false (default), matching is case-insensitive
     * @param maxResults    cap on the number of returned match records (files are
     *                      always fully counted); extra matches set {@code truncated=true}
     */
    public Map<String, Object> searchLines(String filePath, String query, boolean caseSensitive, int maxResults) {
        return searchLines(filePath, query, caseSensitive, maxResults, null);
    }

    /**
     * Grep-like search across the decompiled sources of every class in a container,
     * optionally restricted to entries whose path starts with {@code entryFilter}.
     *
     * <p>{@code entryFilter} lets an agent narrow a search to a package or a single
     * class (e.g. {@code "org/apache/kafka/"} or {@code "com/example/Foo.class"})
     * instead of decompiling every class in a large jar — both faster and less noisy.
     * A {@code null}/empty filter searches the whole container.</p>
     */
    public Map<String, Object> searchLines(String filePath, String query, boolean caseSensitive, int maxResults, String entryFilter) {
        if (query == null || query.isEmpty()) {
            throw new IllegalArgumentException("query must not be empty");
        }
        Container c = open(filePath);
        String needle = caseSensitive ? query : query.toLowerCase();
        String filter = (entryFilter == null || entryFilter.isEmpty()) ? null : entryFilter;

        List<Map<String, Object>> matches = new ArrayList<>();
        java.util.LinkedHashSet<String> files = new java.util.LinkedHashSet<>();
        int totalMatches = 0;
        int scannedClasses = 0;

        for (Container.Entry e : api.collectEntries(c.getRoot())) {
            String p = e.getPath();
            if (e.isDirectory() || !p.endsWith(".class")) continue;
            if (filter != null && !p.startsWith(filter)) continue;
            scannedClasses++;
            String src = decompile(e, api.getPreferences());
            if (src == null) continue;
            String[] lines = src.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                String clean = stripLinePrefix(lines[i]);
                String hay = caseSensitive ? clean : clean.toLowerCase();
                if (hay.contains(needle)) {
                    totalMatches++;
                    files.add(p);
                    if (matches.size() < maxResults) {
                        Map<String, Object> m = new java.util.LinkedHashMap<>();
                        m.put("path", p);
                        m.put("line", i + 1);
                        m.put("text", clean.trim());
                        matches.add(m);
                    }
                }
            }
        }

        Map<String, Object> res = new java.util.LinkedHashMap<>();
        res.put("query", query);
        res.put("case_sensitive", caseSensitive);
        res.put("entry_filter", filter == null ? "" : filter);
        res.put("scanned_class_count", scannedClasses);
        res.put("file_hit_count", files.size());
        res.put("match_count", totalMatches);
        res.put("truncated", totalMatches > matches.size());
        res.put("matches", matches);
        res.put("files", new ArrayList<>(files));
        return res;
    }

    /**
     * Lightweight overview of a container: its type, class count, and the set of
     * top-level packages — enough for an agent to decide which tool to call next
     * without fetching the full (potentially huge) entry list.
     */
    public Map<String, Object> inspect(String filePath) {
        Container c = open(filePath);
        List<Map<String, Object>> entries = listEntriesStructured(filePath);

        int classCount = 0;
        int fileCount = 0;
        long totalSize = 0;
        java.util.LinkedHashSet<String> packages = new java.util.LinkedHashSet<>();
        for (Map<String, Object> e : entries) {
            Object dir = e.get("dir");
            Object path = e.get("path");
            Object size = e.get("size");
            if (!(path instanceof String)) continue;
            String p = (String) path;
            if (Boolean.FALSE.equals(dir)) {
                fileCount++;
                if (size instanceof Number) totalSize += ((Number) size).longValue();
                if (p.endsWith(".class")) {
                    classCount++;
                    // Group by a meaningful package depth: take class path segments up to the
                    // one holding a '$' or the final class name, capped at 4 levels so deep
                    // hierarchies still collapse to a readable overview.
                    int depth = 0;
                    int cut = -1;
                    for (int i = 0; i < p.length() && depth < 4; i++) {
                        if (p.charAt(i) == '/') {
                            depth++;
                            cut = i;
                        }
                    }
                    if (depth >= 2) {
                        packages.add(p.substring(0, cut));
                    } else if (cut > 0) {
                        packages.add(p.substring(0, cut));
                    } else {
                        packages.add("(default)");
                    }
                }
            }
        }

        Map<String, Object> res = new java.util.LinkedHashMap<>();
        res.put("file", filePath);
        res.put("container_type", c.getType());
        res.put("entry_count", entries.size());
        res.put("class_count", classCount);
        res.put("file_count", fileCount);
        res.put("total_uncompressed_bytes", totalSize);
        res.put("top_level_packages", new ArrayList<>(packages));
        res.put("note", classCount == 0
                ? "No .class entries found; container may not hold JVM bytecode."
                : ("Use list_classes to enumerate all " + classCount + " class paths."));
        return res;
    }

    /** Strip the leading {@code /* NN *}{@code /} line-number metadata the printer emits. */
    protected static String stripLinePrefix(String line) {
        return line.replaceFirst("^\\s*/\\*.*?\\*/\\s?", "");
    }

    protected static boolean boolPref(Map<String, String> prefs, String key, boolean def) {
        String v = (prefs == null) ? null : prefs.get(key);
        return (v == null) ? def : Boolean.parseBoolean(v);
    }


    /**
     * Save all decompiled sources of a container to a directory (mirrors "Save All Sources").
     *
     * @return the list of written file paths.
     */
    public List<String> saveAllSources(String filePath, String outputDir) {
        Container c = open(filePath);
        Path rootPath = Paths.get(outputDir);
        rootPath.toFile().mkdirs();

        List<String> written = new ArrayList<>();
        SourceSaver.Controller controller = () -> false; // never cancelled
        SourceSaver.Listener listener = path -> written.add(path.toString());

        SourceSaver rootSaver = api.getSourceSaver(c.getRoot());
        if (rootSaver == null) {
            throw new IllegalStateException("No SourceSaver for container type: " + c.getType());
        }
        try {
            rootSaver.saveContent(api, controller, listener, rootPath, rootPath, c.getRoot());
        } catch (Throwable t) {
            assert ExceptionUtil.printStackTrace(t);
            throw new RuntimeException("Save failed: " + t.getMessage(), t);
        }
        return written;
    }
}
