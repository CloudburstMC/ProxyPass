package org.cloudburstmc.proxypass.ui.components;

import lombok.extern.log4j.Log4j2;
import org.cloudburstmc.proxypass.capture.CaptureFile;
import org.cloudburstmc.proxypass.capture.CaptureHeader;
import org.cloudburstmc.proxypass.ui.Theme;

import javax.annotation.Nullable;
import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

/**
 * The sessions so far in a sidebar, newest first, and the selected one beside it.
 */
@Log4j2
public class SessionsPanel extends JPanel {

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final String ENTRY = "<html><nobr><b>%1$s</b>&nbsp; <span style='color:%2$s'>%3$s</span><br><span style='color:%2$s'>%4$s &nbsp;·&nbsp; %5$,d packets</span></nobr></html>";
    private static final int CLOSE_WIDTH = 28;
    private static final int SIDEBAR_WIDTH = 230;

    private final DefaultListModel<SessionView> sessions = new DefaultListModel<>();
    private final JList<SessionView> list = new JList<>(this.sessions) {
        @Override
        protected void processMouseEvent(MouseEvent e) {
            SessionView target = SessionsPanel.this.closeButtonAt(e);
            if (target == null) {
                super.processMouseEvent(e);
            } else if (e.getID() == MouseEvent.MOUSE_PRESSED && SwingUtilities.isLeftMouseButton(e)) {
                SessionsPanel.this.close(target);
            }
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }
    };
    private final CardLayout cards = new CardLayout();
    private final JPanel views = new JPanel(this.cards);
    private final JLabel empty = new JLabel("", SwingConstants.CENTER);
    private final JLabel opening = new JLabel("", SwingConstants.CENTER);
    private final JProgressBar openProgress = new JProgressBar(0, 100);
    private final JButton open = new JButton("Open capture…");
    private final File sessionsDir;
    private final Runnable onChange;

    @Nullable
    private SwingWorker<CaptureFile.Capture, Void> reading;
    private int hovered = -1;

    /**
     * @param sessionsDir Where the open dialog starts, the folder session logs are written to
     * @param onChange    Told when a session is added or closed
     */
    public SessionsPanel(File sessionsDir, Runnable onChange) {
        super(new BorderLayout());
        this.sessionsDir = sessionsDir;
        this.onChange = onChange;

        this.empty.setForeground(Theme.muted());
        this.setEmptyText("Start the proxy, then join it from Minecraft.");
        this.views.add(this.empty, "empty");
        this.views.add(this.openingView(), "opening");

        this.list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        this.list.setCellRenderer(new SessionRenderer());
        this.list.addListSelectionListener(ignored -> this.showSelected());
        this.list.addMouseMotionListener(new MouseMotionAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                SessionsPanel.this.setHovered(SessionsPanel.this.indexAt(e.getPoint()));
            }
        });
        this.list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseExited(MouseEvent e) {
                SessionsPanel.this.setHovered(-1);
            }

            @Override
            public void mousePressed(MouseEvent e) {
                SessionsPanel.this.showMenu(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                SessionsPanel.this.showMenu(e);
            }
        });
        this.list.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "close");
        this.list.getActionMap().put("close", Shortcuts.action(this::closeSelected));
        Shortcuts.bind(this, KeyEvent.VK_O, this::open);
        Shortcuts.bind(this, KeyEvent.VK_F, () -> this.withSelected(SessionView::focusSearch));
        Shortcuts.bind(this, KeyEvent.VK_S, () -> this.withSelected(SessionView::save));
        Shortcuts.bind(this, KeyEvent.VK_W, this::closeSelected);

        this.open.setToolTipText("Open a saved session or a session log (packets.jsonl) (" + Shortcuts.text(KeyEvent.VK_O) + ")");
        this.open.addActionListener(ignored -> this.open());

        JPanel actions = new JPanel(new BorderLayout());
        actions.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        actions.add(this.open, BorderLayout.CENTER);

        JPanel sidebar = new JPanel(new BorderLayout());
        JScrollPane scroll = new JScrollPane(this.list);
        scroll.setBorder(null);
        sidebar.add(scroll, BorderLayout.CENTER);
        sidebar.add(actions, BorderLayout.SOUTH);
        sidebar.setPreferredSize(new Dimension(SIDEBAR_WIDTH, 0));
        sidebar.setMinimumSize(new Dimension(SIDEBAR_WIDTH, 0));

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, sidebar, this.views);
        split.setBorder(null);
        this.add(split, BorderLayout.CENTER);
    }

    public void setEmptyText(String text) {
        this.empty.setText("<html><div style='text-align:center'><b>No session open</b><br><br>" + text + "<br>Or open a saved capture from the sidebar.</div></html>");
    }

    public SessionView add(CaptureHeader header, @Nullable Path file) {
        SessionView view = new SessionView(header, file, this.list::repaint);
        this.views.add(view, key(view));

        SessionView current = this.list.getSelectedValue();
        boolean reading = current != null && (current.getFile() != null || current.isConnected());
        this.sessions.add(0, view);
        if (file != null || !reading) {
            this.list.setSelectedIndex(0);
        }

        this.onChange.run();
        return view;
    }

    private void closeSelected() {
        this.withSelected(this::close);
    }

    private void withSelected(Consumer<SessionView> action) {
        SessionView view = this.list.getSelectedValue();
        if (view != null) {
            action.accept(view);
        }
    }

    public void close(SessionView view) {
        int index = this.sessions.indexOf(view);
        if (index < 0) {
            return;
        }

        boolean wasSelected = this.list.getSelectedValue() == view;
        this.sessions.remove(index);
        this.views.remove(view);
        view.close();

        if (wasSelected && !this.sessions.isEmpty()) {
            this.list.setSelectedIndex(Math.min(index, this.sessions.size() - 1));
        }

        this.hovered = -1;
        this.showSelected();
        this.onChange.run();
    }

    public int liveCount() {
        int live = 0;
        for (int i = 0; i < this.sessions.size(); i++) {
            if (this.sessions.get(i).isConnected()) {
                live++;
            }
        }

        return live;
    }

    private void closeAllExceptLive() {
        for (int i = this.sessions.size() - 1; i >= 0; i--) {
            SessionView view = this.sessions.get(i);
            if (!view.isConnected()) {
                this.close(view);
            }
        }
    }

    private void showMenu(MouseEvent e) {
        int index = this.indexAt(e.getPoint());
        if (!e.isPopupTrigger() || index < 0) {
            return;
        }

        SessionView view = this.sessions.get(index);
        this.list.setSelectedIndex(index);

        JMenuItem close = new JMenuItem(view.isConnected() ? "Close (player stays connected)" : "Close");
        close.addActionListener(ignored -> this.close(view));
        JMenuItem others = new JMenuItem("Close all except live");
        others.addActionListener(ignored -> this.closeAllExceptLive());

        JPopupMenu menu = new JPopupMenu();
        menu.add(close);
        menu.add(others);
        menu.show(this.list, e.getX(), e.getY());
    }

    @Nullable
    private SessionView closeButtonAt(MouseEvent e) {
        int index = this.indexAt(e.getPoint());
        if (index < 0 || (index != this.hovered && index != this.list.getSelectedIndex())) {
            return null;
        }

        Rectangle bounds = this.list.getCellBounds(index, index);
        return e.getX() >= bounds.x + bounds.width - CLOSE_WIDTH ? this.sessions.get(index) : null;
    }

    private int indexAt(Point point) {
        int index = this.list.locationToIndex(point);
        boolean inside = index >= 0 && this.list.getCellBounds(index, index).contains(point);
        return inside ? index : -1;
    }

    private void setHovered(int index) {
        if (this.hovered != index) {
            this.hovered = index;
            this.list.repaint();
        }
    }

    private void open() {
        JFileChooser chooser = new JFileChooser(this.sessionsDir.isDirectory() ? this.sessionsDir : null);
        chooser.setDialogTitle("Open capture");
        chooser.setFileFilter(new FileNameExtensionFilter("ProxyPass captures (*.jsonl)", "jsonl"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }

        this.read(chooser.getSelectedFile().toPath());
    }

    private void read(Path path) {
        this.opening.setText("Opening " + path.getFileName() + "…");
        this.openProgress.setValue(0);
        this.open.setEnabled(false);
        this.cards.show(this.views, "opening");

        SwingWorker<CaptureFile.Capture, Void> worker = new SwingWorker<>() {
            @Override
            protected CaptureFile.Capture doInBackground() throws IOException {
                return CaptureFile.read(path, PacketTable.MAX_PACKETS, progress -> this.setProgress((int) (progress * 100)));
            }

            @Override
            protected void done() {
                SessionsPanel.this.opened(this, path);
            }
        };

        worker.addPropertyChangeListener(e -> {
            if ("progress".equals(e.getPropertyName())) {
                this.openProgress.setValue((int) e.getNewValue());
            }
        });

        this.reading = worker;
        worker.execute();
    }

    private void opened(SwingWorker<CaptureFile.Capture, Void> worker, Path path) {
        this.reading = null;
        this.open.setEnabled(true);

        try {
            CaptureFile.Capture capture = worker.get();
            this.add(capture.header(), path).addAll(capture);
        } catch (CancellationException e) {
            this.showSelected();
        } catch (ExecutionException e) {
            this.showSelected();
            log.error("Unable to open {}", path, e.getCause());
            JOptionPane.showMessageDialog(this,
                    "Unable to open " + path.getFileName() + ":\n" + e.getCause().getMessage(),
                    "Open capture", JOptionPane.ERROR_MESSAGE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private JComponent openingView() {
        this.opening.setForeground(Theme.muted());
        this.openProgress.setStringPainted(true);
        this.openProgress.setPreferredSize(new Dimension(320, this.openProgress.getPreferredSize().height));

        JButton cancel = new JButton("Cancel");
        cancel.addActionListener(ignored -> {
            if (this.reading != null) {
                this.reading.cancel(true);
            }
        });

        JPanel content = new JPanel(new GridLayout(0, 1, 0, 10));
        content.add(this.opening);
        content.add(this.openProgress);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 0));
        buttons.add(cancel);
        content.add(buttons);

        JPanel centered = new JPanel(new GridBagLayout());
        centered.add(content);
        return centered;
    }

    private void showSelected() {
        SessionView view = this.list.getSelectedValue();
        this.cards.show(this.views, view == null ? "empty" : key(view));
    }

    private static String key(SessionView view) {
        return String.valueOf(System.identityHashCode(view));
    }

    private final class SessionRenderer extends JPanel implements ListCellRenderer<SessionView> {

        private final DefaultListCellRenderer text = new DefaultListCellRenderer();
        private final JLabel closeButton = new JLabel("×", SwingConstants.CENTER);

        SessionRenderer() {
            super(new BorderLayout());
            this.closeButton.setPreferredSize(new Dimension(CLOSE_WIDTH, 0));
            this.closeButton.setFont(this.closeButton.getFont().deriveFont(15f));
            this.add(this.text, BorderLayout.CENTER);
            this.add(this.closeButton, BorderLayout.EAST);
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends SessionView> list, SessionView view, int index, boolean selected, boolean focused) {
            this.text.getListCellRendererComponent(list, view, index, selected, false);
            this.setBackground(this.text.getBackground());

            String state;
            if (view.getFile() != null) {
                state = "▤ Opened";
            } else if (view.isConnected()) {
                state = "<span style='color:%s'>●</span> Live".formatted(Theme.hex(Theme.connected()));
            } else {
                state = "○ Disconnected";
            }

            Color details = selected ? list.getSelectionForeground() : Theme.muted();
            this.text.setText(ENTRY.formatted(escape(view.getHeader().player()), Theme.hex(details), CLOCK.format(view.getHeader().start()), state, view.packetCount()));
            this.text.setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 0));
            this.setToolTipText(view.getFile() == null ? null : view.getFile().toString());

            boolean closable = selected || index == SessionsPanel.this.hovered;
            this.closeButton.setForeground(closable ? details : this.text.getBackground());
            this.closeButton.setToolTipText(view.isConnected() ? "Close; the player stays connected" : "Close");

            return this;
        }

        private static String escape(String text) {
            return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        }
    }
}
