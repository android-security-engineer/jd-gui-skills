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
        FileLoader loader = getFileLoader(file);
        if (loader == null || !loader.accept(this, file)) {
            return null;
        }

        // For zip-based containers, open the jar/zip file system and use its root as rootPath;
        // for plain files/dirs, use the file system path directly.
        Path rootPath;
        String name = file.getName().toLowerCase();
        boolean zipLike = name.endsWith(".jar") || name.endsWith(".zip") || name.endsWith(".war")
                || name.endsWith(".ear") || name.endsWith(".apk") || name.endsWith(".aar") || name.endsWith(".kar");
        if (zipLike && file.isFile()) {
            try {
                URI fileUri = file.toURI();
                URI uri = new URI("jar:" + fileUri.getScheme(), fileUri.getHost(), fileUri.getPath() + "!/", null);
                FileSystem fs;
                try {
                    fs = FileSystems.getFileSystem(uri);
                } catch (FileSystemNotFoundException e) {
                    fs = FileSystems.newFileSystem(uri, Collections.emptyMap());
                }
                rootPath = fs.getRootDirectories().iterator().next();
            } catch (Exception e) {
                throw new RuntimeException("Cannot open zip-like container " + file + ": " + e, e);
            }
        } else {
            rootPath = Paths.get(file.toURI());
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
