package org.cloudburstmc.proxypass.ui.components;

import com.formdev.flatlaf.FlatClientProperties;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.log4j.Log4j2;
import org.cloudburstmc.proxypass.capture.CaptureFile;
import org.cloudburstmc.proxypass.capture.CaptureHeader;
import org.cloudburstmc.proxypass.capture.CapturedPacket;
import org.cloudburstmc.proxypass.ui.Theme;
import org.cloudburstmc.proxypass.ui.components.swing.Listeners;

import javax.annotation.Nullable;
import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** One player's session, live or opened from a file: its packets, the filters over them and the selected packet. */
@Log4j2
public class SessionView extends JPanel {

    private static final int INSPECTOR_MIN_WIDTH = 360;
    private static final String[] DIRECTIONS = {"Both directions", "Server to client", "Client to server"};
    private static final String[] STAGES = {"Received + changes", "Received", "Encoded", "All records"};
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault());

    @Getter
    private final CaptureHeader header;
    @Getter
    @Nullable
    private final Path file;

    private final Runnable onChange;
    private final PacketTable table;
    private final PacketInspector inspector;
    private final JTextField search = new JTextField();
    private final JComboBox<String> direction = new JComboBox<>(DIRECTIONS);
    private final JComboBox<String> stage = new JComboBox<>(STAGES);
    private final JButton types = new JButton();
    private final JButton latest = new JButton("↓ Jump to latest");
    private final JToggleButton pause = new JToggleButton("Pause");
    private final JLabel counts = new JLabel();
    private final List<CapturedPacket> held = new ArrayList<>();

    @Setter
    private Runnable onClosed = () -> {};
    @Getter
    private boolean connected;
    private PacketFilterDialog.Selection selection = new PacketFilterDialog.Selection(Set.of(), false);

    /**
     * @param file     The file the session was opened from, or null for a live session
     * @param onChange Told when the state or counts change, for the sessions list
     */
    public SessionView(CaptureHeader header, @Nullable Path file, Runnable onChange) {
        super(new BorderLayout());
        this.header = header;
        this.file = file;
        this.connected = file == null;
        this.onChange = onChange;

        this.table = new PacketTable(header.start());
        this.inspector = new PacketInspector(header.start(), this.table::selectNextRelated);

        this.table.getSelectionModel().addListSelectionListener(e -> {
            if (e.getValueIsAdjusting()) {
                return;
            }

            this.inspector.show(this.table.selected());
            this.updateRelated();
            this.updateLatest();
        });

        this.add(this.filters(), BorderLayout.NORTH);
        this.add(this.packetsAndInspector(), BorderLayout.CENTER);
        this.add(this.actions(), BorderLayout.SOUTH);
        this.applyFilter();
    }

    public void add(CapturedPacket packet) {
        if (this.pause.isSelected()) {
            if (this.held.size() == PacketTable.MAX_PACKETS) {
                this.held.removeFirst();
            }

            this.held.add(packet);
            this.pause.setText("Resume · %,d new".formatted(this.held.size()));
            return;
        }

        this.table.add(packet);
        PacketTable.Row selected = this.table.selected();
        CapturedPacket.Observation current = selected == null ? null : selected.packet().observation();
        CapturedPacket.Observation incoming = packet.observation();
        if (current != null && incoming != null && current.correlation() == incoming.correlation()) {
            this.updateRelated();
        }
        this.updateCounts();
    }

    public void addAll(CaptureFile.Capture capture) {
        this.table.addAll(capture.skipped(), capture.packets());
        this.updateCounts();
    }

    public void close() {
        this.connected = false;
        this.onClosed.run();
        this.table.clear();
        this.held.clear();
    }

    public void markDisconnected() {
        this.connected = false;
        this.onChange.run();
    }

    public int packetCount() {
        return this.table.heldCount() + this.table.droppedCount();
    }

    private JSplitPane packetsAndInspector() {
        JScrollPane packets = new JScrollPane(this.table);
        packets.getViewport().addChangeListener(ignored -> this.updateLatest());

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, packets, this.inspector);
        split.setResizeWeight(0.55);
        split.setContinuousLayout(true);
        split.setBorder(null);
        split.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                if (split.getWidth() > 0) {
                    int room = split.getWidth() - INSPECTOR_MIN_WIDTH - split.getDividerSize();
                    split.setDividerLocation(Math.min(packets.getPreferredSize().width, room));
                    split.removeComponentListener(this);
                }
            }
        });

        return split;
    }

    private JComponent filters() {
        this.search.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "Filter by packet name (" + Shortcuts.text(KeyEvent.VK_F) + ")");
        this.search.putClientProperty(FlatClientProperties.TEXT_FIELD_SHOW_CLEAR_BUTTON, true);
        this.search.setColumns(18);
        this.search.setMaximumSize(new Dimension(280, Integer.MAX_VALUE));
        Listeners.onTextChange(this.search, this::applyFilter);

        this.direction.addActionListener(ignored -> this.applyFilter());
        this.direction.setMaximumSize(this.direction.getPreferredSize());
        this.direction.getAccessibleContext().setAccessibleName("Packet direction");
        this.stage.getAccessibleContext().setAccessibleName("Capture stage");
        this.stage.setToolTipText("Received + changes leaves out encoded copies the proxy forwarded unchanged");
        this.stage.addActionListener(ignored -> this.applyFilter());
        this.stage.setMaximumSize(this.stage.getPreferredSize());

        this.types.setToolTipText("Choose which packet types this list shows");
        this.types.putClientProperty(FlatClientProperties.STYLE, "borderWidth: 1; borderColor: $Component.borderColor");
        this.types.addActionListener(ignored -> new PacketFilterDialog(SwingUtilities.getWindowAncestor(this),
                this.selection, selection -> {
                    this.selection = selection;
                    this.applyFilter();
                }).setVisible(true)
        );

        JToolBar bar = toolBar();
        bar.add(this.search);
        bar.add(Box.createHorizontalStrut(6));
        bar.add(this.direction);
        bar.add(Box.createHorizontalStrut(6));
        bar.add(this.stage);
        bar.add(Box.createHorizontalStrut(6));
        bar.add(this.types);
        return bar;
    }

    private JComponent actions() {
        this.latest.setToolTipText("Scroll to the newest packet and keep it in view as more arrive");
        this.latest.addActionListener(ignored -> this.table.followNewest());

        this.pause.setToolTipText("Hold new packets back from this list; the proxy keeps forwarding and logging them");
        this.pause.addActionListener(ignored -> this.togglePause());
        this.pause.setVisible(this.file == null);

        JButton save = new JButton("Save…");
        save.setToolTipText("Save this session's packets to a file you can open later (" + Shortcuts.text(KeyEvent.VK_S) + ")");
        save.addActionListener(ignored -> this.save());

        JButton clear = new JButton("Clear");
        clear.setToolTipText("Remove every packet from this list");
        clear.addActionListener(ignored -> {
            this.table.clear();
            this.held.clear();
            this.updatePause();
            this.updateCounts();
        });

        this.counts.setForeground(Theme.muted());

        JToolBar bar = toolBar();
        bar.add(this.counts);
        bar.add(Box.createHorizontalGlue());
        bar.add(this.latest);
        bar.addSeparator();
        bar.add(this.pause);
        bar.addSeparator();
        bar.add(save);
        bar.add(clear);

        return bar;
    }

    private static JToolBar toolBar() {
        JToolBar bar = new JToolBar();
        bar.setFloatable(false);
        bar.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        return bar;
    }

    private void togglePause() {
        if (!this.pause.isSelected()) {
            this.held.forEach(this.table::add);
            this.held.clear();
            this.updateRelated();
            this.updateCounts();
        }

        this.updatePause();
    }

    private void updatePause() {
        boolean paused = this.pause.isSelected();
        this.pause.setText(!paused ? "Pause" : "Resume · %,d new".formatted(this.held.size()));
    }

    private void updateLatest() {
        this.latest.setVisible(!this.table.isFollowing());
    }

    private void updateRelated() {
        this.inspector.setRelatedAvailable(this.table.hasRelatedSelection());
    }

    public void focusSearch() {
        this.search.requestFocusInWindow();
        this.search.selectAll();
    }

    public void save() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Save session");
        chooser.setFileFilter(new FileNameExtensionFilter("ProxyPass captures (*.jsonl)", "jsonl"));
        String name = "%s-%s.jsonl".formatted(this.header.player(), FILE_TIME.format(this.header.start()));
        chooser.setSelectedFile(new File(name));

        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }

        Path path = chooser.getSelectedFile().toPath();
        if (!path.getFileName().toString().contains(".")) {
            path = path.resolveSibling(path.getFileName() + ".jsonl");
        }

        try {
            CaptureFile.write(path, this.header, this.table.packets());
        } catch (IOException e) {
            log.error("Unable to save the session to {}", path, e);
            JOptionPane.showMessageDialog(this, "Unable to save the session:\n" + e.getMessage(), "Save session", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static boolean showsStage(int stage, CapturedPacket.Observation observation) {
        if (observation == null) {
            return stage != 2;
        }

        boolean received = observation.stage() == CapturedPacket.Stage.RECEIVED;
        return switch (stage) {
            case 0 -> received || !observation.rawForward();
            case 1 -> received;
            case 2 -> !received;
            default -> true;
        };
    }

    private void applyFilter() {
        String query = this.search.getText().trim().toLowerCase(Locale.ROOT);
        int direction = this.direction.getSelectedIndex();
        int stage = this.stage.getSelectedIndex();
        Set<String> types = this.selection.types();
        boolean onlyThese = this.selection.onlyThese();

        this.table.setFilter(packet -> {
            boolean clientBound = packet.direction() == CapturedPacket.Direction.CLIENT_BOUND;
            CapturedPacket.Observation observation = packet.observation();
            return types.contains(packet.name()) == onlyThese
                    && (direction == 0 || (direction == 1) == clientBound)
                    && showsStage(stage, observation)
                    && (query.isEmpty() || packet.name().toLowerCase(Locale.ROOT).contains(query)
            );
        });
        this.updateRelated();

        String typesText;
        if (onlyThese) {
            typesText = "Types: only %d".formatted(types.size());
        } else if (types.isEmpty()) {
            typesText = "Types: all";
        } else {
            typesText = "Types: %d hidden".formatted(types.size());
        }

        this.types.setText(typesText + "  ▾");
        this.updateCounts();
    }

    private void updateCounts() {
        int held = this.table.heldCount();
        int shown = this.table.shownCount();
        int dropped = this.table.droppedCount();
        String text = shown == held ? "%,d records".formatted(held) : "%,d of %,d records".formatted(shown, held);
        if (dropped > 0) {
            text += " (%,d older removed)".formatted(dropped);
        }

        this.counts.setText(text);
        this.updateLatest();
        this.onChange.run();
    }
}
