/*
 * Copyright (c) 2008-2019 Emmanuel Dupuy.
 * This project is distributed under the GPLv3 license.
 * This is a Copyleft license that gives you the right to use,
 * copy and modify the code freely for non-commercial purposes.
 */

package org.jd.gui.mcp.headless;

import com.googlecode.d2j.dex.Dex2jar;
import com.googlecode.d2j.reader.BaseDexFileReader;
import com.googlecode.d2j.reader.DexFileReader;
import com.googlecode.d2j.reader.MultiDexFileReader;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Translates Android Dalvik bytecode (.apk / .dex) into a standard JVM .class jar so
 * that JD-Core can decompile it.
 *
 * <p>JD-GUI itself only understands JVM bytecode (jar/war/ear/dir/class); it has no DEX
 * support. This converter bridges the gap using the vendored dex2jar stack
 * ({@code com.googlecode.d2j}): it reads all DEX sections of an APK (multi-dex aware) or
 * a bare .dex file and emits a temporary jar of .class files. The rest of the headless
 * pipeline then opens that jar exactly like any other jar.</p>
 *
 * <p>Conversions are cached per source file (keyed by absolute path + length + mtime) so
 * repeated tool calls on the same APK reuse one jar instead of re-translating.</p>
 */
public final class DexConverter {

    private DexConverter() {}

    /** source-file fingerprint -> converted jar (kept for the JVM lifetime). */
    private static final Map<String, File> CACHE = new ConcurrentHashMap<>();

    /** True if the path looks like Android Dalvik input we must translate first. */
    public static boolean isDex(File file) {
        if (file == null) return false;
        String n = file.getName().toLowerCase(Locale.ROOT);
        return n.endsWith(".apk") || n.endsWith(".dex");
    }

    /**
     * Translate an .apk/.dex to a jar of JVM .class files.
     *
     * @return the generated jar file (a temp file), reused on subsequent calls.
     * @throws java.io.IOException if the file cannot be read or contains no DEX section.
     */
    public static File toClassJar(File dexOrApk) throws Exception {
        String key = dexOrApk.getAbsolutePath() + "|" + dexOrApk.length() + "|" + dexOrApk.lastModified();
        File cached = CACHE.get(key);
        if (cached != null && cached.isFile()) {
            return cached;
        }

        byte[] bytes = Files.readAllBytes(dexOrApk.toPath());
        BaseDexFileReader reader = openReader(dexOrApk, bytes);
        if (reader == null || reader.getClassNames().isEmpty()) {
            throw new IllegalArgumentException(
                    "No Dalvik classes found in " + dexOrApk.getName()
                    + " (not a valid APK/DEX, or it contains no classes.dex).");
        }

        Path out = Files.createTempFile("jdgui-dex2jar-", ".jar");
        // Delete the placeholder file dex2jar expects to create itself.
        Files.deleteIfExists(out);

        Dex2jar.from(reader)
               .topoLogicalSort()      // stable output ordering
               .skipDebug(false)       // keep line numbers where present
               .noCode(false)
               .to(out);

        File jar = out.toFile();
        jar.deleteOnExit();
        CACHE.put(key, jar);
        return jar;
    }

    /**
     * Pick the right reader: {@link MultiDexFileReader} for APK/zip inputs (handles
     * classes.dex, classes2.dex, ...), a plain {@link DexFileReader} for a bare .dex.
     */
    private static BaseDexFileReader openReader(File file, byte[] bytes) throws Exception {
        String n = file.getName().toLowerCase(Locale.ROOT);
        if (n.endsWith(".dex")) {
            // A raw dex file may still be handed to MultiDexFileReader if it is actually
            // a zip; but the common case is a single classic dex, so read it directly.
            if (looksLikeDex(bytes)) {
                return new DexFileReader(bytes);
            }
        }
        // APK (or a .dex that is really a zip / multi-dex bundle).
        return MultiDexFileReader.open(bytes);
    }

    /** Dex magic is "dex\n0xx\0". */
    private static boolean looksLikeDex(byte[] b) {
        return b.length >= 4 && b[0] == 'd' && b[1] == 'e' && b[2] == 'x' && b[3] == '\n';
    }
}
