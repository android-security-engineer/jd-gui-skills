/*
 * Copyright (c) 2008-2019 Emmanuel Dupuy.
 * This project is distributed under the GPLv3 license.
 * This is a Copyleft license that gives you the right to use,
 * copy and modify the code freely for non-commercial purposes.
 */

package org.jd.gui.mcp.headed;

import org.jd.gui.api.feature.UriGettable;
import org.jd.gui.controller.MainController;
import org.jd.gui.model.configuration.Configuration;
import org.jd.gui.service.configuration.ConfigurationPersister;
import org.jd.gui.service.configuration.ConfigurationPersisterService;
import org.jd.gui.util.exception.ExceptionUtil;
import org.jd.gui.view.MainView;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Field;
import java.net.URI;
import java.util.Collections;

/**
 * Drives the existing JD-GUI Swing window (no new UI is created).
 *
 * <p>The real {@link MainController} + {@link MainView} are launched exactly as the
 * normal application does, so the interface genuinely changes as the model acts.
 * This class adds only: opening files programmatically, capturing screenshots of
 * the main frame, and reading the current page's text.</p>
 *
 * <p>Requires an X display. On a headless server run under Xvfb:
 * <pre>
 *   Xvfb :99 -screen 0 1280x900x24 &amp;
 *   DISPLAY=:99 java -jar jd-gui-mcp.jar --mode headed
 * </pre></p>
 */
public class HeadedSession {

    protected MainController controller;
    protected Configuration configuration;

    public void start() {
        // Load configuration the same way App.main does, so GUI preferences
        // (e.g. JdGuiPreferences.errorBackgroundColor) have their defaults set.
        ConfigurationPersister persister = ConfigurationPersisterService.getInstance().get();
        configuration = persister.load();
        // Run GUI creation on the EDT, then block until the main frame is visible.
        try {
            if (SwingUtilities.isEventDispatchThread()) {
                initOnEdt();
            } else {
                SwingUtilities.invokeAndWait(this::initOnEdt);
            }
        } catch (Exception e) {
            throw new RuntimeException("Failed to start headed session: " + e, e);
        }
        // Wait for the main frame to become displayable.
        waitForFrame();
    }

    protected void initOnEdt() {
        controller = new MainController(configuration);
        controller.show(Collections.emptyList());
    }

    protected void waitForFrame() {
        long deadline = System.currentTimeMillis() + 30000;
        while (System.currentTimeMillis() < deadline) {
            JFrame frame = getMainFrame();
            if (frame != null && frame.isDisplayable()) {
                return;
            }
            try { Thread.sleep(100); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); return; }
        }
    }

    /** Open a file in the running GUI (mirrors the user's File > Open action). */
    public void openFile(String path) {
        File f = new File(path);
        try {
            SwingUtilities.invokeAndWait(() -> {
                // Give the window a reasonable size and lay it out before opening.
                JFrame frame = getMainFrame();
                if (frame != null) {
                    frame.setSize(1024, 768);
                    frame.validate();
                }
                try {
                    controller.openFile(f);
                } catch (Throwable t) {
                    System.err.println("[jd-gui-mcp] openFile threw: " + t);
                    t.printStackTrace();
                }
            });
        } catch (Exception e) {
            System.err.println("[jd-gui-mcp] openFile EDT invocation failed: " + e);
        }
        // Give the EDT a moment to open, index, and lay out.
        try { Thread.sleep(3000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
    }

    /**
     * Capture the main frame as a PNG byte array.
     *
     * <p>Renders the frame directly into a BufferedImage via {@code paint(Graphics)}
     * rather than a screen Robot capture: this is reliable under Xvfb (where the
     * window may not be frontmost on the virtual screen) and reflects the actual
     * component tree, so already-opened panels are captured even if their tab is not
     * the selected one on screen.</p>
     */
    public byte[] captureMainFrame() {
        JFrame frame = getMainFrame();
        if (frame == null) return null;
        final BufferedImage[] holder = new BufferedImage[1];
        try {
            SwingUtilities.invokeAndWait(() -> {
                Dimension size = frame.getSize();
                if (size == null || size.width <= 0 || size.height <= 0) {
                    size = new Dimension(800, 600);
                }
                BufferedImage img = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = img.createGraphics();
                try {
                    frame.validate();
                    frame.repaint();
                    frame.paint(g);   // paints the JRootPane: menu bar + content pane + panels
                } finally {
                    g.dispose();
                }
                holder[0] = img;
            });
        } catch (Exception e) {
            return null;
        }
        if (holder[0] == null) return null;
        try {
            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(holder[0], "png", baos);
            return baos.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    /** Text of the currently selected source page, or null if no class is open in a tab. */
    public String getCurrentPageText() {
        try {
            final String[] out = new String[1];
            SwingUtilities.invokeAndWait(() -> {
                JComponent page = getSelectedMainPanel();
                if (page == null) return;
                out[0] = readTextAreaText(page);
            });
            return out[0];
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Open a specific class in the running GUI, as if the user double-clicked it
     * in the tree. The interface changes: a new source tab appears and becomes
     * selected. Returns true if the URI was accepted by the GUI.
     *
     * <p>The entry is resolved through the same SPI used by the headless layer
     * (so the entry URI matches what the GUI expects), then handed to
     * {@link MainController#openURI(URI)} — exactly the path the GUI takes when
     * a user opens a class from the tree.</p>
     *
     * @param containerFile the jar/apk/dir currently open in the GUI
     * @param entryPath     entry path of the class, e.g. "com/example/Foo.class"
     * @return the entry URI that was opened, or null if the entry was not found
     */
    public String openClass(String containerFile, String entryPath) {
        // Resolve the entry via the headless data layer (same SPI as the GUI).
        org.jd.gui.mcp.headless.HeadlessApi api = new org.jd.gui.mcp.headless.HeadlessApi();
        org.jd.gui.api.model.Container c = api.openFile(new File(containerFile));
        if (c == null) return null;
        org.jd.gui.api.model.Container.Entry target = null;
        for (org.jd.gui.api.model.Container.Entry e : api.collectEntries(c.getRoot())) {
            if (!e.isDirectory() && e.getPath().equals(entryPath)) {
                target = e;
                break;
            }
        }
        if (target == null) return null;
        URI uri = target.getUri();

        try {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    controller.openURI(uri);
                } catch (Throwable t) {
                    System.err.println("[jd-gui-mcp] openURI threw: " + t);
                    t.printStackTrace();
                }
            });
        } catch (Exception e) {
            System.err.println("[jd-gui-mcp] openClass EDT invocation failed: " + e);
        }
        // Let the EDT open the page and lay out the source view.
        try { Thread.sleep(1500); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
        return uri.toString();
    }

    // --- additional GUI operations (mirror user menu/keyboard actions) --- //

    /** Close the currently selected tab (File > Close / Ctrl+W). */
    public boolean closeCurrentTab() {
        MainView<?> view = getMainView();
        if (view == null) return false;
        try {
            SwingUtilities.invokeAndWait(() -> view.closeCurrentTab());
        } catch (Exception e) {
            System.err.println("[jd-gui-mcp] closeCurrentTab failed: " + e);
            return false;
        }
        sleep(500);
        return true;
    }

    /** Number of open tabs in the main tabbed panel. */
    public int getTabCount() {
        JTabbedPane tabs = getTabbedPane();
        return tabs == null ? 0 : tabs.getTabCount();
    }

    /** Title of each open tab (so the model can pick which to switch to). */
    public java.util.List<String> getTabTitles() {
        JTabbedPane tabs = getTabbedPane();
        java.util.List<String> titles = new java.util.ArrayList<>();
        if (tabs != null) {
            for (int i = 0; i < tabs.getTabCount(); i++) {
                titles.add(tabs.getTitleAt(i));
            }
        }
        return titles;
    }

    /** Switch to tab at the given 0-based index (clicking that tab). */
    public boolean selectTab(int index) {
        JTabbedPane tabs = getTabbedPane();
        if (tabs == null || index < 0 || index >= tabs.getTabCount()) return false;
        try {
            SwingUtilities.invokeAndWait(() -> tabs.setSelectedIndex(index));
        } catch (Exception e) {
            System.err.println("[jd-gui-mcp] selectTab failed: " + e);
            return false;
        }
        sleep(400);
        return true;
    }

    /**
     * Find text in the current source page (Edit > Find). Drives the real find
     * machinery via {@link org.jd.gui.api.feature.ContentSearchable}: shows the
     * find panel, highlights matches, and jumps to the next/previous occurrence.
     *
     * @return true if the current page supports search and the find was applied
     */
    public boolean findInPage(String text, boolean caseSensitive, boolean forward) {
        final JComponent page = getCurrentPage();
        if (!(page instanceof org.jd.gui.api.feature.ContentSearchable)) return false;
        final org.jd.gui.api.feature.ContentSearchable cs = (org.jd.gui.api.feature.ContentSearchable) page;
        final MainView<?> view = getMainView();
        try {
            SwingUtilities.invokeAndWait(() -> {
                if (view != null) view.showFindPanel();
                cs.highlightText(text, caseSensitive);
                if (forward) cs.findNext(text, caseSensitive); else cs.findPrevious(text, caseSensitive);
            });
        } catch (Exception e) {
            System.err.println("[jd-gui-mcp] findInPage failed: " + e);
            return false;
        }
        sleep(400);
        return true;
    }

    /** Jump to a line number in the current source page (Navigation > Go to Line). */
    public boolean goToLine(int line) {
        JComponent page = getCurrentPage();
        if (!(page instanceof org.jd.gui.api.feature.LineNumberNavigable)) return false;
        final org.jd.gui.api.feature.LineNumberNavigable lnn = (org.jd.gui.api.feature.LineNumberNavigable) page;
        try {
            SwingUtilities.invokeAndWait(() -> lnn.goToLineNumber(line));
        } catch (Exception e) {
            System.err.println("[jd-gui-mcp] goToLine failed: " + e);
            return false;
        }
        sleep(400);
        return true;
    }

    /** Copy the current selection (Edit > Copy). Returns false if page not copyable. */
    public boolean copySelection() {
        JComponent page = getCurrentPage();
        if (!(page instanceof org.jd.gui.api.feature.ContentCopyable)) return false;
        try {
            SwingUtilities.invokeAndWait(() -> ((org.jd.gui.api.feature.ContentCopyable) page).copy());
        } catch (Exception e) {
            System.err.println("[jd-gui-mcp] copy failed: " + e);
            return false;
        }
        return true;
    }

    /** Select all text in the current source page (Edit > Select All). */
    public boolean selectAll() {
        JComponent page = getCurrentPage();
        if (!(page instanceof org.jd.gui.api.feature.ContentSelectable)) return false;
        try {
            SwingUtilities.invokeAndWait(() -> ((org.jd.gui.api.feature.ContentSelectable) page).selectAll());
        } catch (Exception e) {
            System.err.println("[jd-gui-mcp] selectAll failed: " + e);
            return false;
        }
        sleep(300);
        return true;
    }

    /** Navigate history forward/backward (Navigation > Forward / Back). */
    public boolean navigateHistory(boolean forward) {
        try {
            Field hf = MainController.class.getDeclaredField("history");
            hf.setAccessible(true);
            Object history = hf.get(controller);
            if (history == null) return false;
            java.lang.reflect.Method m = history.getClass().getMethod(forward ? "forward" : "backward");
            Object uri = m.invoke(history);
            if (uri == null) return false;
            SwingUtilities.invokeAndWait(() -> controller.openURI((URI) uri));
        } catch (Exception e) {
            System.err.println("[jd-gui-mcp] navigateHistory failed: " + e);
            return false;
        }
        sleep(800);
        return true;
    }

    /**
     * Trigger a menu item by path, e.g. ("Help", "About..."). Mirrors the user
     * clicking that menu item. Works for any menu item including ones that open
     * non-modal dialogs (Go to Line, Open Type, Search ...).
     *
     * @return true if the menu item was found and clicked
     */
    public boolean triggerMenu(String menuName, String itemName) {
        final boolean[] ok = new boolean[]{false};
        try {
            SwingUtilities.invokeAndWait(() -> {
                JFrame frame = getMainFrame();
                if (frame == null) return;
                JMenuBar bar = frame.getJMenuBar();
                if (bar == null) return;
                for (int i = 0; i < bar.getMenuCount(); i++) {
                    JMenu menu = bar.getMenu(i);
                    if (menu == null) continue;
                    if (menuName.equalsIgnoreCase(menu.getText())) {
                        menu.doClick(); // force populate
                        for (int j = 0; j < menu.getItemCount(); j++) {
                            JMenuItem item = menu.getItem(j);
                            if (item != null && itemName.equalsIgnoreCase(item.getText())) {
                                item.doClick();
                                ok[0] = true;
                                return;
                            }
                        }
                    }
                }
            });
        } catch (Exception e) {
            System.err.println("[jd-gui-mcp] triggerMenu failed: " + e);
            return false;
        }
        sleep(400);
        return ok[0];
    }

    /**
     * Drive a non-modal dialog opened by a menu action: fill its text field and
     * click its confirm button. Used by Open Type / Search / Go to Line flows.
     *
     * <p>Flow: the caller has just triggered the menu item (which shows the
     * dialog); this method locates the visible {@link JDialog} whose title
     * contains {@code dialogTitle}, types {@code inputText} into its first
     * {@link javax.swing.JTextField}, then clicks the button whose text matches
     * one of {@code confirmTexts}.</p>
     *
     * @return true if the dialog was found, filled, and confirmed
     */
    public boolean operateDialog(String dialogTitle, String inputText, String[] confirmTexts) {
        // Phase 1: type the query into the dialog's text field. This fires the
        // dialog's DocumentListener, which kicks off an async index search that
        // populates a result JList (Open Type) or JTree (Search).
        try {
            SwingUtilities.invokeAndWait(() -> {
                JDialog dialog = findOwnedDialog(dialogTitle);
                if (dialog == null) return;
                JTextField field = findChild(dialog.getContentPane(), JTextField.class);
                if (field != null) {
                    field.setText("");
                    field.setText(inputText);
                }
            });
        } catch (Exception e) {
            System.err.println("[jd-gui-mcp] operateDialog fill failed: " + e);
            return false;
        }

        // Phase 2: wait for results to appear. The index may still be building
        // right after gui_open_file, so re-fire the query each iteration until
        // the result list/tree is populated (or we time out).
        boolean populated = false;
        for (int i = 0; i < 30 && !populated; i++) {   // up to ~9s
            sleep(300);
            final boolean[] has = new boolean[]{false};
            try {
                SwingUtilities.invokeAndWait(() -> {
                    JDialog dialog = findOwnedDialog(dialogTitle);
                    if (dialog == null) return;
                    JList<?> list = findChild(dialog.getContentPane(), JList.class);
                    JTree tree = findChild(dialog.getContentPane(), JTree.class);
                    if (list != null && list.getModel().getSize() > 0) { has[0] = true; return; }
                    if (tree != null && tree.getRowCount() > 0) { has[0] = true; return; }
                    // still empty: re-fire the query so a late-ready index re-searches
                    JTextField field = findChild(dialog.getContentPane(), JTextField.class);
                    if (field != null) { field.setText(""); field.setText(inputText); }
                });
            } catch (Exception e) {
                break;
            }
            populated = has[0];
        }

        // Phase 3: select the first result and click the confirm button. The
        // Open button is disabled until something is selected, so selection must
        // happen first.
        final boolean[] ok = new boolean[]{false};
        try {
            SwingUtilities.invokeAndWait(() -> {
                JDialog dialog = findOwnedDialog(dialogTitle);
                if (dialog == null) return;
                // Select the first result. Open Type's JList enables its confirm
                // button via a ListSelectionListener; the Search JTree does NOT —
                // its Open button is only enabled when the tree gains focus. So we
                // give the results view focus (mimicking a human clicking it) and,
                // as a robust fallback, force-enable the confirm button when a real
                // selection exists.
                boolean hasSelection = false;
                JComponent results = null;
                JList<?> list = findChild(dialog.getContentPane(), JList.class);
                if (list != null && list.getModel().getSize() > 0) {
                    list.setSelectedIndex(0);
                    results = list;
                    hasSelection = true;
                }
                JTree tree = findChild(dialog.getContentPane(), JTree.class);
                if (tree != null && tree.getRowCount() > 0) {
                    if (tree.getSelectionCount() == 0) selectFirstLeaf(tree);
                    results = tree;
                    hasSelection = tree.getSelectionCount() > 0;
                }
                if (results != null) results.requestFocusInWindow();

                JButton btn = findButtonByText(dialog.getContentPane(), confirmTexts);
                if (btn == null) {
                    javax.swing.JRootPane rp = dialog.getRootPane();
                    if (rp != null) btn = rp.getDefaultButton();
                }
                if (btn != null) {
                    if (!btn.isEnabled() && hasSelection) btn.setEnabled(true);
                    if (btn.isEnabled()) {
                        btn.doClick();
                        ok[0] = true;
                    }
                }
            });
        } catch (Exception e) {
            System.err.println("[jd-gui-mcp] operateDialog confirm failed: " + e);
            return false;
        }
        // wait for the dialog's callback to take effect (openURI navigation)
        sleep(1200);
        return ok[0] && populated;
    }

    /** Expand and select the first leaf row of a results tree (so Open navigates to a real match). */
    protected void selectFirstLeaf(JTree tree) {
        // Expand rows so leaves become visible, then pick the first leaf.
        for (int r = 0; r < tree.getRowCount(); r++) {
            tree.expandRow(r);
        }
        for (int r = 0; r < tree.getRowCount(); r++) {
            javax.swing.tree.TreePath path = tree.getPathForRow(r);
            if (path != null && tree.getModel().isLeaf(path.getLastPathComponent())) {
                tree.setSelectionRow(r);
                tree.scrollRowToVisible(r);
                return;
            }
        }
        // No leaf found: fall back to selecting the first row.
        if (tree.getRowCount() > 0) tree.setSelectionRow(0);
    }

    /** Convenience: trigger a menu item that opens a dialog, then fill+confirm the dialog. */
    public boolean triggerDialogAction(String menuName, String itemName, String dialogTitle, String inputText, String[] confirmTexts) {
        if (!triggerMenu(menuName, itemName)) return false;
        return operateDialog(dialogTitle, inputText, confirmTexts);
    }

    protected void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
    }

    protected JButton findButtonByText(Container c, String[] texts) {
        if (texts == null) return null;
        for (Component child : c.getComponents()) {
            if (child instanceof JButton) {
                String label = ((JButton) child).getText();
                if (label != null) {
                    String trimmed = label.trim();
                    for (String t : texts) {
                        // Match on trimmed equality, or substring containment, so that
                        // buttons like "   Ok   " still match "Ok".
                        if (trimmed.equalsIgnoreCase(t) || trimmed.toLowerCase().contains(t.toLowerCase())) {
                            return (JButton) child;
                        }
                    }
                }
            }
            if (child instanceof Container) {
                JButton found = findButtonByText((Container) child, texts);
                if (found != null) return found;
            }
        }
        return null;
    }

    protected JDialog findOwnedDialog(String titlePart) {
        JFrame frame = getMainFrame();
        if (frame == null) return null;
        for (Window w : frame.getOwnedWindows()) {
            if (w instanceof JDialog && w.isVisible()) {
                String t = ((JDialog) w).getTitle();
                if (t != null && t.contains(titlePart)) return (JDialog) w;
            }
        }
        return null;
    }

    public MainController getController() { return controller; }

    // --- reflection into MainController/MainView (protected fields) --- //

    protected JFrame getMainFrame() {
        MainView<?> view = getMainView();
        return (view == null) ? null : view.getMainFrame();
    }

    @SuppressWarnings("unchecked")
    protected MainView<?> getMainView() {
        try {
            Field f = MainController.class.getDeclaredField("mainView");
            f.setAccessible(true);
            return (MainView<?>) f.get(controller);
        } catch (Exception e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    protected JComponent getSelectedMainPanel() {
        MainView<?> view = getMainView();
        if (view == null) return null;
        try {
            return (JComponent) view.getSelectedMainPanel();
        } catch (Exception e) {
            return null;
        }
    }

    /** The controller's current page (the active source/ContainerPanel), via reflection. */
    protected JComponent getCurrentPage() {
        try {
            Field f = MainController.class.getDeclaredField("currentPage");
            f.setAccessible(true);
            return (JComponent) f.get(controller);
        } catch (Exception e) {
            return getSelectedMainPanel();
        }
    }

    /**
     * The tabbed pane holding the open <em>class pages</em> the user sees.
     *
     * <p>When a container (jar/apk/dir) is open, the selected main panel is a
     * {@code ContainerPanel} (tree + inner {@code TabbedPanel}). Each class the
     * user double-clicks becomes a tab in that <em>inner</em> pane. We return the
     * inner pane — found by walking down from the selected panel (the outer
     * container pane is a parent, so {@link #findChild} never reaches it) — so
     * that list/select/count operate on class pages (titles are class names) and
     * stay consistent with {@link #closeCurrentTab()}, which closes the current
     * class page. Falls back to the outer container pane if no inner pane exists
     * (e.g. only a single non-container file is open).</p>
     */
    @SuppressWarnings("unchecked")
    protected JTabbedPane getTabbedPane() {
        JComponent panel = getSelectedMainPanel();
        if (panel != null) {
            JTabbedPane inner = findChild(panel, JTabbedPane.class);
            if (inner != null) return inner;
        }
        MainView<?> view = getMainView();
        if (view == null) return null;
        try {
            Field f = MainView.class.getDeclaredField("mainTabbedPanel");
            f.setAccessible(true);
            Object mtp = f.get(view);
            if (mtp == null) return null;
            java.lang.reflect.Method m = mtp.getClass().getMethod("getTabbedPane");
            return (JTabbedPane) m.invoke(mtp);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Walk the component tree to find the active source text.
     *
     * <p>When a container is open, the selected main panel is a {@code ContainerPanel}
     * (tree + tabbed pane). The currently shown class lives in the selected tab of the
     * inner {@link JTabbedPane} as a {@code ClassFilePage} holding an
     * {@code RSyntaxTextArea} (a {@link JTextArea} subclass).</p>
     */
    protected String readTextAreaText(JComponent page) {
        if (page == null) return null;
        // If the top panel is a tabbed container, look at its selected tab first.
        JTabbedPane tabs = findChild(page, JTabbedPane.class);
        if (tabs != null) {
            Component sel = tabs.getSelectedComponent();
            if (sel instanceof JComponent) {
                JTextArea ta = findChild((Container) sel, JTextArea.class);
                if (ta != null) return ta.getText();
            }
            return null; // container open but no class tab selected
        }
        // Otherwise the page itself may be a source page.
        JTextArea ta = findChild(page, JTextArea.class);
        return ta == null ? null : ta.getText();
    }

    protected <T> T findChild(Container c, Class<T> type) {
        if (type.isInstance(c)) return type.cast(c);
        for (Component child : c.getComponents()) {
            if (type.isInstance(child)) return type.cast(child);
            if (child instanceof Container) {
                T found = findChild((Container) child, type);
                if (found != null) return found;
            }
        }
        return null;
    }
}
