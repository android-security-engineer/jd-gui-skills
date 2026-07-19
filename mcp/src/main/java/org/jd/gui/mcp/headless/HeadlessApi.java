/*
 * Copyright (c) 2008-2019 Emmanuel Dupuy.
 * This project is distributed under the GPLv3 license.
 * This is a Copyleft license that gives you the right to use,
 * copy and modify the code freely for non-commercial purposes.
 */

package org.jd.gui.mcp.headless;

import org.jd.gui.api.API;
import org.jd.gui.api.feature.UriGettable;
import org.jd.gui.api.model.Container;
import org.jd.gui.api.model.Indexes;
import org.jd.gui.model.configuration.Configuration;
import org.jd.gui.service.container.ContainerFactoryService;
import org.jd.gui.service.fileloader.FileLoaderService;
import org.jd.gui.service.indexer.IndexerService;
import org.jd.gui.service.sourceloader.SourceLoaderService;
import org.jd.gui.service.sourcesaver.SourceSaverService;
import org.jd.gui.service.type.TypeFactoryService;
import org.jd.gui.service.treenode.TreeNodeFactoryService;
import org.jd.gui.service.uriloader.UriLoaderService;
import org.jd.gui.spi.*;

import javax.swing.*;
import java.io.File;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;

/**
 * Headless implementation of {@link API}.
 *
 * <p>This is a stripped-down counterpart of {@code MainController}: it keeps only the
 * SPI plumbing needed to open a container and decompile sources, and drops every
 * Swing/View dependency ({@code mainView}, {@code JOptionPane}, {@code JFileChooser},
 * the various GUI controllers ...). It runs without an X display.</p>
 *
 * <p>The decompilation path does NOT go through {@code openURI}/{@code addPanel} (those
 * are wired to create Swing pages). Instead containers are built directly via
 * {@link ContainerFactoryService}, and sources are produced via
 * {@link SourceSaverService} / {@link SourceLoaderService}.</p>
 */
public class HeadlessApi implements API {

    protected final Configuration configuration;
    protected final Map<String, String> preferences;

    /** uri-string -> opened Container, kept for repeated lookups. */
    protected final Map<String, Container> containers = new ConcurrentHashMap<>();

    /**
     * Guards the zip-open critical section in {@link #openFile(File)}.
     * {@code FileSystems.newFileSystem} is not thread-safe and a cache miss plus
     * container construction must be atomic to avoid two threads racing on the
     * same URI (which would leak a FileSystem or throw). Cache hits return before
     * acquiring this lock.
     */
    protected final Object openFileLock = new Object();

    public HeadlessApi() {
        this.configuration = new Configuration();
        this.preferences = defaultPreferences();
        configuration.setPreferences(preferences);
    }

    /** Preferences aligned with the keys read by ClassFileSourceSaverProvider. */
    protected static Map<String, String> defaultPreferences() {
        Map<String, String> p = new HashMap<>();
        p.put("ClassFileDecompilerPreferences.realignLineNumbers", "true");
        p.put("ClassFileDecompilerPreferences.escapeUnicodeCharacters", "false");
        p.put("ClassFileSaverPreferences.writeLineNumbers", "true");
        p.put("ClassFileSaverPreferences.writeMetadata", "false");
        p.put("JdGuiPreferences.jdCoreVersion", "1.1.3");
        return p;
    }

    // --- Container handling (headless core) --- //

    /**
     * Open a file (jar/war/ear/apk/zip/class/dir) as a Container and remember it.
     *
     * <p>This mirrors {@code AbstractFileLoaderProvider.load} / {@code ZipFileLoaderProvider.load}:
     * a wrapping parent entry is created, a {@link ContainerFactory} builds the container,
     * and the parent's children are wired to the container root. Unlike the GUI path it
     * does NOT create any panel (so no Swing is touched).</p>
     *
     * @return the container, or null if no factory accepted the file.
     */
    public Container openFile(File file) {
        if (file == null || !file.exists()) {
            return null;
        }

        // Server-mode context reuse: a long-lived MCP process may open the same
        // file many times across consecutive list_classes / decompile_file /
        // search_in_sources calls. Return the cached Container instead of
        // re-running FileSystems.newFileSystem + ContainerFactory.make every time.
        // The cache key is the originally requested file's URI (consistent with
        // the put() calls below for both single-class and normal paths).
        String cacheKey = file.toURI().toString();
        Container cached = containers.get(cacheKey);
        if (cached != null) {
            return cached;
        }

        // Directories and single .class files go through GenericContainerFactory
        // directly. The FileLoader chain for these (ClassFileLoaderProvider /
        // AbstractTypeFileLoaderProvider) builds a Swing mainPanel and opens a
        // page via UriOpenable — that path is GUI-only and unreachable headless.
        // GenericContainer over a directory recurses to .class entries, and over
        // a single .class yields a one-entry container; both then work with the
        // normal decompile / search / save flow.
        //
        // A single .class file cannot itself be a GenericContainer root:
        // GenericContainer treats file entries as zip-like and tries
        // FileSystems.newFileSystem on the .class, which throws
        // ProviderNotFoundException. So open the .class's *parent directory*
        // instead — the .class becomes one entry in it, and tools address it by
        // its path just like any class inside a jar.
        boolean isSingleClass = file.isFile() && file.getName().toLowerCase().endsWith(".class");
        File containerFile;
        if (isSingleClass) {
            // A single .class must be opened from its package root, not its
            // immediate parent dir: GenericContainer keys entry paths relative
            // to the container root, so the entry for com/example/Foo.class only
            // resolves when the root is the directory above the top package
            // (e.g. .../classes, under which com/example/Foo.class lives).
            containerFile = packageRootFor(file);
            if (containerFile == null) {
                // Could not determine a package root (e.g. default package);
                // fall back to the immediate parent so the class is still reachable.
                containerFile = file.getParentFile();
            }
            if (containerFile == null) {
                return null;
            }
        } else {
            containerFile = file;
        }
        boolean isDir = containerFile.isDirectory();

        Path rootPath;
        String name = containerFile.getName().toLowerCase();
        boolean zipLike = name.endsWith(".jar") || name.endsWith(".zip") || name.endsWith(".war")
                || name.endsWith(".ear") || name.endsWith(".apk") || name.endsWith(".aar") || name.endsWith(".kar");
        if (zipLike && containerFile.isFile()) {
            // newFileSystem is not thread-safe; once a HeadlessApi is shared
            // (e.g. headed tools, or a server handling back-to-back calls),
            // two threads can race on the same URI. Serialize the open. The
            // cache-hit check above already let concurrent repeat opens through.
            synchronized (openFileLock) {
                // Re-check the cache inside the lock: another thread may have
                // opened the same file while we waited.
                cached = containers.get(cacheKey);
                if (cached != null) {
                    return cached;
                }
                try {
                    URI fileUri = containerFile.toURI();
                    URI uri = new URI("jar:" + fileUri.getScheme(), fileUri.getHost(), fileUri.getPath() + "!/", null);
                    FileSystem fs;
                    try {
                        fs = FileSystems.getFileSystem(uri);
                    } catch (FileSystemNotFoundException e) {
                        fs = FileSystems.newFileSystem(uri, Collections.emptyMap());
                    }
                    rootPath = fs.getRootDirectories().iterator().next();
                } catch (Exception e) {
                    throw new RuntimeException("Cannot open zip-like container " + containerFile + ": " + e, e);
                }
            }
        } else {
            rootPath = Paths.get(containerFile.toURI());
        }

        if (isDir || isSingleClass) {
            ContainerFactory factory = getContainerFactory(rootPath);
            if (factory == null) {
                return null;
            }
            ParentEntry parentEntry = new ParentEntry(containerFile);
            Container container = factory.make(this, parentEntry, rootPath);
            if (container != null) {
                parentEntry.setChildren(container.getRoot().getChildren());
                // Keyed by the originally requested file so callers (decompile/search
                // re-opening the same path) hit the cache even for single-class inputs.
                containers.put(file.toURI().toString(), container);
            }
            return container;
        }

        FileLoader loader = getFileLoader(file);
        if (loader == null || !loader.accept(this, file)) {
            return null;
        }

        ContainerFactory factory = getContainerFactory(rootPath);
        if (factory == null) {
            return null;
        }
        ParentEntry parentEntry = new ParentEntry(file);
        Container container = factory.make(this, parentEntry, rootPath);
        if (container != null) {
            parentEntry.setChildren(container.getRoot().getChildren());
            containers.put(file.toURI().toString(), container);
        }
        return container;
    }

    /**
     * Find the package-root directory for a single .class file: walk up from the
     * file's parent while the relative path matches the class's internal name
     * (package/internal-name with '/' separators). Returns null for the default
     * package or if the on-disk layout doesn't match the declared package.
     */
    protected static File packageRootFor(File classFile) {
        try (java.io.BufferedInputStream bis = new java.io.BufferedInputStream(new java.io.FileInputStream(classFile))) {
            org.objectweb.asm.ClassReader cr = new org.objectweb.asm.ClassReader(bis);
            String internal = cr.getClassName(); // e.g. "org/jd/gui/api/model/Container"
            String[] segs = internal.split("/"); // [org, jd, gui, api, model, Container]
            // The file name (minus ".class") must match the last segment (the class name).
            String leaf = classFile.getName();
            if (!leaf.endsWith(".class") || !leaf.substring(0, leaf.length() - 6).equals(segs[segs.length - 1])) {
                return null;
            }
            // Walk up the parent directories matching the package segments (all but last),
            // from the deepest toward the top.
            File cur = classFile.getParentFile();
            for (int i = segs.length - 2; i >= 0; i--) {
                if (cur == null || !cur.getName().equals(segs[i])) {
                    return null; // layout doesn't match package
                }
                cur = cur.getParentFile();
            }
            return cur; // the directory above the top package segment
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Close and forget the container opened from {@code file}, releasing the
     * underlying zip {@link FileSystem} if one was created. Safe to call on a
     * file that was never opened (no-op). Returns true if a container was
     * actually removed.
     *
     * <p>Use in a long-lived server to drop a large jar from memory once the
     * agent is done with it, instead of letting it accumulate across many opens.</p>
     */
    public boolean closeContainer(File file) {
        if (file == null) return false;
        String key = file.toURI().toString();
        Container removed = containers.remove(key);
        if (removed == null) return false;
        closeContainerFileSystem(removed);
        return true;
    }

    /**
     * Close every opened container. Intended for explicit session reset in a
     * long-lived server. Returns the number of containers that were dropped.
     */
    public int closeAllContainers() {
        int n = 0;
        // Snapshot the keys to avoid CME while removing during iteration.
        for (String key : new ArrayList<>(containers.keySet())) {
            Container c = containers.remove(key);
            if (c == null) continue;
            n++;
            closeContainerFileSystem(c);
        }
        return n;
    }

    /** Number of containers currently held in the cache (for diagnostics / resource awareness). */
    public int openContainerCount() {
        return containers.size();
    }

    /** Best-effort close of the zip FileSystem backing a container root, if any. */
    protected void closeContainerFileSystem(Container c) {
        try {
            URI rootUri = c.getRoot().getUri();
            if (rootUri == null) return;
            FileSystem fs = null;
            try {
                fs = FileSystems.getFileSystem(rootUri);
            } catch (FileSystemNotFoundException | IllegalArgumentException e) {
                // not a zip filesystem (e.g. a directory container) — nothing to close
            }
            if (fs != null) {
                fs.close();
            }
        } catch (Exception e) {
            // Closing is best-effort; the container is already removed from the
            // cache so it won't be reused. Log to stderr without breaking the call.
            System.err.println("[jd-gui-mcp] closeContainer: " + e);
        }
    }

    /**
     * Minimal stand-in for {@code AbstractFileLoaderProvider.ContainerEntry}: wraps the
     * outer file as the parent entry of the container root. Only the bits the container
     * / source-saver chain actually call are implemented.
     */
    protected static class ParentEntry implements Container.Entry {
        protected final File file;
        protected final URI uri;
        protected final String path;
        protected Collection<Container.Entry> children = Collections.emptyList();

        ParentEntry(File file) {
            this.file = file;
            this.uri = file.toURI();
            String p = uri.getPath();
            this.path = (p != null && p.endsWith("/")) ? p.substring(0, p.length() - 1) : (p == null ? "" : p);
        }

        void setChildren(Collection<Container.Entry> c) { this.children = c; }

        @Override public Container getContainer() { return null; }
        @Override public Container.Entry getParent() { return null; }
        @Override public URI getUri() { return uri; }
        @Override public String getPath() { return path; }
        @Override public boolean isDirectory() { return file.isDirectory(); }
        @Override public long length() { return file.length(); }
        @Override public Collection<Container.Entry> getChildren() { return children; }

        @Override
        public java.io.InputStream getInputStream() {
            try {
                return new java.io.BufferedInputStream(new java.io.FileInputStream(file));
            } catch (java.io.FileNotFoundException e) {
                return null;
            }
        }
    }

    public Container getContainer(String uri) {
        return containers.get(uri);
    }

    /** Recursively collect every entry under root. */
    public List<Container.Entry> collectEntries(Container.Entry root) {
        List<Container.Entry> out = new ArrayList<>();
        collectEntries(root, out);
        return out;
    }

    protected void collectEntries(Container.Entry entry, List<Container.Entry> out) {
        out.add(entry);
        if (entry.isDirectory()) {
            for (Container.Entry child : entry.getChildren()) {
                collectEntries(child, out);
            }
        }
    }

    // --- API: SPI wiring (no GUI) --- //

    @Override public FileLoader getFileLoader(File file) { return FileLoaderService.getInstance().get(this, file); }

    @Override public ContainerFactory getContainerFactory(Path rootPath) { return ContainerFactoryService.getInstance().get(this, rootPath); }

    @Override public SourceSaver getSourceSaver(Container.Entry entry) { return SourceSaverService.getInstance().get(entry); }

    @Override public TreeNodeFactory getTreeNodeFactory(Container.Entry entry) { return TreeNodeFactoryService.getInstance().get(entry); }

    @Override public TypeFactory getTypeFactory(Container.Entry entry) { return TypeFactoryService.getInstance().get(entry); }

    @Override public Indexer getIndexer(Container.Entry entry) { return IndexerService.getInstance().get(entry); }

    @Override public Map<String, String> getPreferences() { return preferences; }

    @Override
    public String getSource(Container.Entry entry) {
        return SourceLoaderService.getInstance().getSource(this, entry);
    }

    @Override
    public void loadSource(Container.Entry entry, LoadSourceListener listener) {
        String src = getSource(entry);
        if (listener != null) {
            listener.sourceLoaded(src);
        }
    }

    @Override
    public File loadSourceFile(Container.Entry entry) {
        return SourceLoaderService.getInstance().getSourceFile(this, entry);
    }

    @Override public Collection<Future<Indexes>> getCollectionOfFutureIndexes() { return Collections.emptyList(); }

    @Override public Collection<Action> getContextualActions(Container.Entry entry, String fragment) { return Collections.emptyList(); }

    @Override public UriLoader getUriLoader(URI uri) { return UriLoaderService.getInstance().get(this, uri); }

    // --- API: GUI-only methods, not reachable in headless mode --- //

    @Override public boolean openURI(URI uri) { return false; }

    @Override public boolean openURI(int x, int y, Collection<Container.Entry> entries, String query, String fragment) { return false; }

    @Override public void addURI(URI uri) { /* no-op */ }

    @Override
    public <T extends JComponent & UriGettable> void addPanel(String title, Icon icon, String tip, T component) {
        throw new UnsupportedOperationException("addPanel is not available in headless mode");
    }

    @Override public PanelFactory getMainPanelFactory(Container container) { return null; }
}
