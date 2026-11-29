package org.cloudburstmc.proxypass.ui.components;

import com.formdev.flatlaf.FlatClientProperties;
import com.google.gson.*;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.proxypass.ProxyPass;
import org.cloudburstmc.proxypass.capture.CapturedPacket;
import org.cloudburstmc.proxypass.ui.Theme;
import tools.jackson.core.JacksonException;

import javax.swing.*;
import javax.swing.tree.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Enumeration;
import java.util.Map;

/**
 * Shows one packet: what it is, its fields as a JSON tree, and its bytes.
 */
public class PacketInspector extends JPanel {

    private static final int INSPECTOR_WIDTH = 460;

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
            .withZone(ZoneId.systemDefault());
    private static final String DETAILS = "<html><span style='color:%s'>%s</span>"
            + " &nbsp;·&nbsp; No. %d &nbsp;·&nbsp; ID %d &nbsp;·&nbsp; %,d bytes"
            + " &nbsp;·&nbsp; +%d.%03d s</html>";

    private final Instant start;
    private final CardLayout cards = new CardLayout();
    private final JLabel title = new JLabel();
    private final JLabel details = new JLabel();
    private final JLabel observation = new JLabel();
    private final JLabel headerDetails = new JLabel();
    private final JButton related = new JButton("Next related");
    private final JTree tree = new JTree(new DefaultTreeModel(null));
    private final CardLayout fieldCards = new CardLayout();
    private final JPanel fields = new JPanel(this.fieldCards);
    private final JTextArea fieldsNote = new JTextArea();
    private final JTextArea hex = new JTextArea();
    private final JToolBar fieldActions;
    private final JPanel stageLine = new JPanel(new BorderLayout(6, 0));

    private PacketTable.Row row;

    public PacketInspector(Instant start, Runnable selectNextRelated) {
        this.start = start;
        this.setPreferredSize(new Dimension(INSPECTOR_WIDTH, 400));
        this.fieldActions = actions(
                action("Expand all", () -> setExpanded(this.tree, this.rootPath(), true)),
                action("Collapse all", () -> setExpanded(this.tree, this.rootPath(), false)),
                action("Copy JSON", this::copyJson)
        );
        this.related.addActionListener(ignored -> selectNextRelated.run());
        this.related.setToolTipText("Select the next record with the same reception ID in this view");
        this.setLayout(this.cards);

        JLabel empty = new JLabel("Select a packet to inspect it", SwingConstants.CENTER);
        empty.setForeground(Theme.muted());
        this.add(empty, "empty");
        this.add(this.content(), "packet");
        this.cards.show(this, "empty");
    }

    public void show(PacketTable.Row row) {
        if (row == null) {
            this.row = null;
            this.cards.show(this, "empty");
            return;
        }

        if (this.row != null && this.row.equals(row)) {
            return;
        }

        this.row = row;
        CapturedPacket packet = row.packet();
        boolean clientbound = packet.direction() == CapturedPacket.Direction.CLIENT_BOUND;
        this.title.setText(packet.blocked() ? packet.name() + "  (blocked, not passed on)" : packet.name());

        Duration since = Duration.between(this.start, packet.time());
        this.details.setText(DETAILS.formatted(
                Theme.hex(clientbound ? Theme.clientbound() : Theme.serverbound()),
                clientbound ? "Server to client" : "Client to server",
                row.number(), packet.id(), packet.bytes().length,
                since.toSeconds(), since.toMillisPart())
        );
        this.details.setToolTipText(CLOCK.format(packet.time()));
        this.showObservation(packet);
        this.showFields(packet);

        this.hex.setText(hexDump(packet.bytes()));
        this.hex.setCaretPosition(0);

        this.cards.show(this, "packet");
    }

    void setRelatedAvailable(boolean available) {
        this.related.setEnabled(available);
    }

    private void showFields(CapturedPacket packet) {
        String json = packet.json();
        for (Component action : this.fieldActions.getComponents()) {
            action.setEnabled(json != null);
        }

        if (json == null) {
            this.fieldsNote.setText(missingFieldsMessage(packet.observation()));
            this.fieldCards.show(this.fields, "note");
            return;
        }

        this.tree.setModel(new DefaultTreeModel(jsonTree(json)));
        for (int i = 0; i < this.tree.getRowCount() && i < 64; i++) {
            if (this.tree.getPathForRow(i).getPathCount() <= 2) {
                this.tree.expandRow(i);
            }
        }
        this.fieldCards.show(this.fields, "tree");
    }

    private static String missingFieldsMessage(CapturedPacket.Observation observed) {
        if (observed != null && observed.rawForward()) {
            return "Forwarded as raw bytes. See the related Received row for decoded fields, or open Hex to view the bytes.";
        }
        if (observed != null && observed.stage() == CapturedPacket.Stage.ENCODED && observed.correlation() != 0) {
            return "No decoded fields for this record. Check the related Received row or open Hex.";
        }
        return "Decoded fields are unavailable. Open Hex to view the captured bytes.";
    }

    private void copyJson() {
        if (this.row != null && this.row.packet().json() != null) {
            copy(prettyJson(this.row.packet().json()));
        }
    }

    private void showObservation(CapturedPacket packet) {
        CapturedPacket.Observation observed = packet.observation();
        boolean known = observed != null;
        this.stageLine.setVisible(known);
        this.headerDetails.setVisible(false);
        if (!known) {
            return;
        }

        String stage = observed.stage() == CapturedPacket.Stage.RECEIVED ? "Received by proxy" : "Encoded for send";
        String reception = observed.correlation() == 0 ? "Made by ProxyPass" : "Reception #" + observed.correlation();
        this.observation.setText(stage + " · " + reception);

        PacketRecipient expected = packet.direction() == CapturedPacket.Direction.CLIENT_BOUND ? PacketRecipient.CLIENT : PacketRecipient.SERVER;
        boolean unusual = observed.sender() != 0 || observed.target() != 0 || observed.recipient() != expected;
        String recipient = observed.recipient() == null ? "Unknown" : observed.recipient().name();
        this.headerDetails.setText("Subclient %d → %d · Declared recipient: %s".formatted(observed.sender(), observed.target(), recipient));
        this.headerDetails.setVisible(unusual);
    }

    private JComponent content() {
        this.title.putClientProperty(FlatClientProperties.STYLE_CLASS, "h3");
        this.details.setForeground(Theme.muted());
        this.headerDetails.setForeground(Theme.muted());

        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        header.setBorder(BorderFactory.createEmptyBorder(8, 10, 6, 10));

        JPanel stage = this.stageLine;
        stage.add(this.observation, BorderLayout.CENTER);
        stage.add(this.related, BorderLayout.EAST);
        stage.setMaximumSize(new Dimension(Integer.MAX_VALUE, stage.getPreferredSize().height));

        for (JComponent line : new JComponent[]{this.title, this.details, stage, this.headerDetails}) {
            line.setAlignmentX(LEFT_ALIGNMENT);
            header.add(line);
        }

        this.tree.setRootVisible(false);
        this.tree.setShowsRootHandles(true);
        this.tree.setCellRenderer(new JsonCellRenderer());
        this.tree.setFont(Theme.monospaced(this.tree));

        this.fieldsNote.setEditable(false);
        this.fieldsNote.setLineWrap(true);
        this.fieldsNote.setWrapStyleWord(true);
        this.fieldsNote.setMargin(new Insets(8, 10, 8, 10));
        this.fieldsNote.setForeground(Theme.muted());
        this.fieldsNote.setBackground(this.tree.getBackground());
        this.fields.add(new JScrollPane(this.tree), "tree");
        this.fields.add(new JScrollPane(this.fieldsNote), "note");

        this.hex.setEditable(false);
        this.hex.setFont(Theme.monospaced(this.hex));
        this.hex.setMargin(new Insets(6, 8, 6, 8));

        JTabbedPane tabs = new JTabbedPane(JTabbedPane.TOP, JTabbedPane.SCROLL_TAB_LAYOUT);
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_TYPE, FlatClientProperties.TABBED_PANE_TAB_TYPE_UNDERLINED);
        tabs.addTab("Fields", this.fields);
        tabs.addTab("Hex", new JScrollPane(this.hex));

        JToolBar hexActions = actions(action("Copy hex", () -> copy(this.hex.getText())));

        JPanel trailing = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        trailing.setOpaque(false);
        trailing.add(this.fieldActions);
        tabs.addChangeListener(ignored -> {
            trailing.removeAll();
            trailing.add(tabs.getSelectedIndex() == 0 ? this.fieldActions : hexActions);
            trailing.revalidate();
            trailing.repaint();
        });
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TRAILING_COMPONENT, trailing);

        JPanel content = new JPanel(new BorderLayout());
        content.add(header, BorderLayout.NORTH);
        content.add(tabs, BorderLayout.CENTER);

        return content;
    }

    private TreePath rootPath() {
        return new TreePath(this.tree.getModel().getRoot());
    }

    private static TreeNode jsonTree(String json) {
        JsonElement root;
        try {
            root = JsonParser.parseString(json);
        } catch (JsonParseException e) {
            root = new JsonPrimitive(json);
        }

        if (root instanceof JsonObject object) {
            object.remove("packetType");
        }

        if (!root.isJsonObject()) {
            JsonObject wrapper = new JsonObject();
            wrapper.add("value", root);
            root = wrapper;
        }

        return new JsonNode(null, null, root);
    }

    private static String hexDump(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        for (int line = 0; line < bytes.length; line += 16) {
            out.append(String.format("%08X  ", line));

            for (int i = 0; i < 16; i++) {
                if (line + i < bytes.length) {
                    out.append(String.format("%02X ", bytes[line + i]));
                } else {
                    out.append("   ");
                }
                if (i == 7) {
                    out.append(' ');
                }
            }

            out.append(" |");
            for (int i = line; i < Math.min(line + 16, bytes.length); i++) {
                out.append(bytes[i] >= ' ' && bytes[i] <= '~' ? (char) bytes[i] : '.');
            }
            out.append("|\n");
        }

        return out.toString();
    }

    private static String prettyJson(String json) {
        try {
            return ProxyPass.JSON_MAPPER.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(ProxyPass.JSON_MAPPER.readTree(json));
        } catch (JacksonException e) {
            return json;
        }
    }

    private static JToolBar actions(JButton... buttons) {
        JToolBar bar = new JToolBar();
        bar.setFloatable(false);
        bar.setOpaque(false);
        for (JButton button : buttons) {
            bar.add(button);
        }

        return bar;
    }

    private static JButton action(String text, Runnable action) {
        JButton button = new JButton(text);
        button.addActionListener(ignored -> action.run());
        return button;
    }

    private static void copy(String text) {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
    }

    private static void setExpanded(JTree tree, TreePath path, boolean expand) {
        TreeNode node = (TreeNode) path.getLastPathComponent();
        for (Enumeration<? extends TreeNode> children = node.children(); children.hasMoreElements(); ) {
            setExpanded(tree, path.pathByAddingChild(children.nextElement()), expand);
        }

        if (expand) {
            tree.expandPath(path);
        } else if (path.getParentPath() != null) {
            tree.collapsePath(path);
        }
    }

    private static final class JsonNode extends DefaultMutableTreeNode {

        private final String key;
        private final Integer index;
        private final JsonElement element;

        JsonNode(String key, Integer index, JsonElement element) {
            this.key = key;
            this.index = index;
            this.element = element;

            if (element.isJsonObject()) {
                for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
                    this.add(new JsonNode(entry.getKey(), null, entry.getValue()));
                }
            } else if (element.isJsonArray()) {
                JsonArray array = element.getAsJsonArray();
                for (int i = 0; i < array.size(); i++) {
                    this.add(new JsonNode(null, i, array.get(i)));
                }
            }
        }
    }

    private static final class JsonCellRenderer extends DefaultTreeCellRenderer {

        JsonCellRenderer() {
            this.setLeafIcon(null);
            this.setOpenIcon(null);
            this.setClosedIcon(null);
        }

        @Override
        public Component getTreeCellRendererComponent(JTree tree, Object value, boolean selected, boolean expanded, boolean leaf, int row, boolean hasFocus) {
            super.getTreeCellRendererComponent(tree, value, selected, expanded, leaf, row, hasFocus);
            if (value instanceof JsonNode node) {
                this.setText(render(node, expanded));
            }

            return this;
        }

        private static String render(JsonNode node, boolean expanded) {
            StringBuilder html = new StringBuilder("<html><nobr>");
            if (node.index != null) {
                html.append(span(Theme.muted(), node.index + ": "));
            } else if (node.key != null) {
                html.append(span(Theme.jsonKey(), escape(node.key))).append(span(Theme.muted(), ": "));
            }

            JsonElement element = node.element;
            if (element.isJsonObject() || element.isJsonArray()) {
                int size = element.isJsonObject() ? element.getAsJsonObject().size() : element.getAsJsonArray().size();
                String brackets = element.isJsonObject() ? "{}" : "[]";
                String noun = element.isJsonObject() ? "field" : "item";
                String summary = brackets.charAt(0) + "…" + brackets.charAt(1) + " " + size + " " + noun + (size == 1 ? "" : "s");
                html.append(span(Theme.muted(), size == 0 ? brackets : expanded ? "" : summary));
            } else if (element.isJsonNull()) {
                html.append(span(Theme.jsonLiteral(), "null"));
            } else {
                JsonPrimitive primitive = element.getAsJsonPrimitive();
                if (primitive.isString()) {
                    html.append(span(Theme.jsonString(), "\"" + escape(primitive.getAsString()) + "\""));
                } else if (primitive.isBoolean()) {
                    html.append(span(Theme.jsonLiteral(), primitive.getAsString()));
                } else {
                    html.append(span(Theme.jsonNumber(), primitive.getAsString()));
                }
            }

            return html.append("</nobr></html>").toString();
        }

        private static String span(Color color, String text) {
            return "<span style='color:" + Theme.hex(color) + "'>" + text + "</span>";
        }

        private static String escape(String text) {
            return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        }
    }
}
