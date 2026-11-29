package org.cloudburstmc.proxypass.ui.components;

import org.cloudburstmc.proxypass.capture.CapturedPacket;
import org.cloudburstmc.proxypass.ui.Theme;

import javax.annotation.Nullable;
import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumn;
import java.awt.*;
import java.awt.font.TextAttribute;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * A session's captured packets in the order they passed. Scrolled to the bottom with nothing
 * selected, it keeps the newest packet in view. It keeps the newest {@link #MAX_PACKETS} only. Used on
 * the event dispatch thread only.
 */
public class PacketTable extends JTable {

    public static final int MAX_PACKETS = 100_000;

    private static final int DROP_BATCH = MAX_PACKETS / 10;

    private static final String[] HEADERS = {"No.", "Time", "Direction", "Packet", "Stage", "ID", "Size"};
    private static final int PACKET_MIN_WIDTH = 160;
    private static final int PACKET_COLUMN = 3;
    private static final int[] ALIGNMENTS = {
            SwingConstants.RIGHT, SwingConstants.RIGHT, SwingConstants.CENTER,
            SwingConstants.LEFT, SwingConstants.LEFT, SwingConstants.RIGHT, SwingConstants.RIGHT
    };

    private static final String CLIENT_BOUND = "S → C";
    private static final String SERVER_BOUND = "C → S";
    private static final String[][] WIDEST = {
            {"9999999"}, {"9999.999"}, {CLIENT_BOUND, SERVER_BOUND}, {}, {"Received", "Encoded"}, {"1023"},
            {"9,999,999 B"}
    };
    private static final String VIOLATION = "PacketViolationWarningPacket";

    private static final Map<TextAttribute, Object> STRUCK_THROUGH = Map.of(TextAttribute.STRIKETHROUGH, TextAttribute.STRIKETHROUGH_ON);

    private final Instant start;
    private final List<Row> rows = new ArrayList<>();
    private final List<Row> shown = new ArrayList<>();
    private final Model model = new Model();

    private Predicate<CapturedPacket> filter = ignored -> true;
    private int added;
    private int dropped;

    public PacketTable(Instant start) {
        this.start = start;

        this.setModel(this.model);
        this.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        this.setFillsViewportHeight(true);
        this.setShowGrid(false);
        this.setIntercellSpacing(new Dimension(0, 0));
        this.getTableHeader().setReorderingAllowed(false);

        FontMetrics metrics = this.getFontMetrics(this.getFont());
        FontMetrics headerMetrics = this.getTableHeader().getFontMetrics(this.getTableHeader().getFont());
        for (int i = 0; i < HEADERS.length; i++) {
            TableColumn column = this.getColumnModel().getColumn(i);
            if (i == PACKET_COLUMN) {
                column.setMinWidth(PACKET_MIN_WIDTH);
                column.setPreferredWidth(PACKET_MIN_WIDTH * 2);
                continue;
            }

            int width = headerMetrics.stringWidth(HEADERS[i]);
            for (String value : WIDEST[i]) {
                width = Math.max(width, metrics.stringWidth(value));
            }

            column.setMinWidth(width + 16);
            column.setMaxWidth(width + 16);
            column.setPreferredWidth(width + 16);
        }

        int preferred = 0;
        for (int i = 0; i < HEADERS.length; i++) {
            preferred += this.getColumnModel().getColumn(i).getPreferredWidth();
        }

        this.setPreferredScrollableViewportSize(new Dimension(preferred, 400));

        this.setDefaultRenderer(Object.class, new Renderer());
        this.getTableHeader().setDefaultRenderer(new HeaderRenderer(this.getTableHeader().getDefaultRenderer()));
    }

    public void add(CapturedPacket packet) {
        boolean following = this.isFollowing();
        Row row = new Row(++this.added, packet);
        this.rows.add(row);

        if (this.rows.size() > MAX_PACKETS + DROP_BATCH) {
            this.rows.subList(0, this.rows.size() - MAX_PACKETS).clear();
            this.dropped = this.added - this.rows.size();
            this.setFilter(this.filter);
            return;
        }

        if (this.filter.test(packet)) {
            this.shown.add(row);
            int index = this.shown.size() - 1;
            this.model.fireTableRowsInserted(index, index);
            if (following) {
                this.scrollRectToVisible(this.getCellRect(index, 0, true));
            }
        }
    }

    public void addAll(int skipped, List<CapturedPacket> packets) {
        boolean following = this.isFollowing();
        this.added += skipped;
        this.dropped += skipped;
        for (CapturedPacket packet : packets) {
            this.rows.add(new Row(++this.added, packet));
        }

        if (this.rows.size() > MAX_PACKETS) {
            this.rows.subList(0, this.rows.size() - MAX_PACKETS).clear();
            this.dropped = this.added - this.rows.size();
        }

        this.setFilter(this.filter);
        if (following) {
            this.scrollToNewest();
        }
    }

    public void setFilter(Predicate<CapturedPacket> filter) {
        boolean following = this.isFollowing();
        Row selected = this.selected();
        this.filter = filter;

        this.shown.clear();
        for (Row row : this.rows) {
            if (filter.test(row.packet())) {
                this.shown.add(row);
            }
        }

        this.model.fireTableDataChanged();

        int index = selected == null ? -1 : this.shown.indexOf(selected);
        if (index >= 0) {
            this.setRowSelectionInterval(index, index);
            this.scrollRectToVisible(this.getCellRect(index, 0, true));
        } else if (following) {
            this.scrollToNewest();
        }
    }

    public boolean isFollowing() {
        Rectangle visible = this.getVisibleRect();
        boolean atBottom = visible.y + visible.height >= this.getHeight() - this.getRowHeight();
        return atBottom && this.getSelectedRow() < 0;
    }

    public void followNewest() {
        this.clearSelection();
        this.scrollToNewest();
    }

    public void clear() {
        this.rows.clear();
        this.shown.clear();
        this.dropped = this.added;
        this.model.fireTableDataChanged();
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
        Container parent = this.getParent();
        if (parent == null) {
            return true;
        }

        int minimum = 0;
        for (int i = 0; i < HEADERS.length; i++) {
            minimum += this.getColumnModel().getColumn(i).getMinWidth();
        }

        return parent.getWidth() >= minimum;
    }

    @Nullable
    public Row selected() {
        int index = this.getSelectedRow();
        return index < 0 ? null : this.shown.get(index);
    }

    public void selectNextRelated() {
        int index = this.nextRelatedIndex();
        if (index >= 0) {
            this.setRowSelectionInterval(index, index);
            this.scrollRectToVisible(this.getCellRect(index, 0, true));
        }
    }

    boolean hasRelatedSelection() {
        return this.nextRelatedIndex() >= 0;
    }

    public List<CapturedPacket> packets() {
        return this.rows.stream().map(Row::packet).toList();
    }

    public int heldCount() {
        return this.rows.size();
    }

    public int shownCount() {
        return this.shown.size();
    }

    public int droppedCount() {
        return this.dropped;
    }

    private int nextRelatedIndex() {
        int current = this.getSelectedRow();
        if (current < 0) {
            return -1;
        }

        CapturedPacket.Observation observation = this.shown.get(current).packet().observation();
        if (observation == null || observation.correlation() == 0) {
            return -1;
        }

        for (int offset = 1; offset < this.shown.size(); offset++) {
            int index = (current + offset) % this.shown.size();
            CapturedPacket.Observation candidate = this.shown.get(index).packet().observation();
            if (candidate != null && candidate.correlation() == observation.correlation()) {
                return index;
            }
        }

        return -1;
    }

    private void scrollToNewest() {
        if (!this.shown.isEmpty()) {
            this.scrollRectToVisible(this.getCellRect(this.shown.size() - 1, 0, true));
        }
    }

    private String time(CapturedPacket packet) {
        Duration since = Duration.between(this.start, packet.time());
        return String.format("%d.%03d", since.toSeconds(), since.toMillisPart());
    }

    public record Row(int number, CapturedPacket packet) {
    }

    private class Model extends AbstractTableModel {

        @Override
        public String getColumnName(int column) {
            return HEADERS[column];
        }

        @Override
        public int getRowCount() {
            return PacketTable.this.shown.size();
        }

        @Override
        public int getColumnCount() {
            return HEADERS.length;
        }

        @Override
        public Object getValueAt(int index, int column) {
            Row row = PacketTable.this.shown.get(index);
            CapturedPacket packet = row.packet();
            return switch (column) {
                case 0 -> row.number();
                case 1 -> PacketTable.this.time(packet);
                case 2 -> packet.direction() == CapturedPacket.Direction.CLIENT_BOUND ? CLIENT_BOUND : SERVER_BOUND;
                case PACKET_COLUMN -> packet.name();
                case 4 -> packet.observation() == null ? "—" : packet.observation().stage() == CapturedPacket.Stage.RECEIVED ? "Received" : "Encoded";
                case 5 -> packet.id();
                case 6 -> String.format("%,d B", packet.bytes().length);
                default -> throw new IllegalArgumentException("No column " + column);
            };
        }
    }

    private class Renderer extends DefaultTableCellRenderer {

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focused, int row, int column) {
            super.getTableCellRendererComponent(table, value, selected, false, row, column);
            CapturedPacket packet = PacketTable.this.shown.get(row).packet();

            this.setHorizontalAlignment(ALIGNMENTS[column]);
            this.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 6));
            Font font = table.getFont();
            this.setFont(packet.blocked() && column == PACKET_COLUMN ? font.deriveFont(STRUCK_THROUGH) : font);

            boolean violation = VIOLATION.equals(packet.name());
            if (column == 1) {
                this.setToolTipText(value.toString() + " s from session start");
            } else if (column == 2) {
                this.setToolTipText(packet.direction() == CapturedPacket.Direction.CLIENT_BOUND ? "Server to client" : "Client to server");
            } else if (column == 4) {
                CapturedPacket.Observation observation = packet.observation();
                if (observation == null) {
                    this.setToolTipText("Stage unavailable in this capture");
                } else {
                    this.setToolTipText(observation.stage() == CapturedPacket.Stage.RECEIVED ? "Received by proxy" : "Encoded for send");
                }
            } else if (column != PACKET_COLUMN) {
                this.setToolTipText(null);
            } else if (violation) {
                this.setToolTipText("The client could not read a packet the server sent");
            } else {
                this.setToolTipText(packet.blocked() ? packet.name() + " (blocked)" : packet.name());
            }

            if (!selected) {
                this.setForeground(switch (column) {
                    case 0, 1, 5 -> Theme.muted();
                    case 2 -> packet.direction() == CapturedPacket.Direction.CLIENT_BOUND ? Theme.clientbound() : Theme.serverbound();
                    case PACKET_COLUMN -> violation ? Theme.warning() : packet.blocked() ? Theme.muted() : table.getForeground();
                    default -> table.getForeground();
                });
            }

            return this;
        }
    }

    private record HeaderRenderer(TableCellRenderer delegate) implements TableCellRenderer {

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focused, int row, int column) {
            Component header = this.delegate.getTableCellRendererComponent(table, value, selected, focused, row, column);
            if (header instanceof JLabel label) {
                label.setHorizontalAlignment(ALIGNMENTS[table.convertColumnIndexToModel(column)]);
            }

            return header;
        }
    }
}
