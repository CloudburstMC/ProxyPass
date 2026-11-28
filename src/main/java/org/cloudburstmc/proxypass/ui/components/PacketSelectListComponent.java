package org.cloudburstmc.proxypass.ui.components;

import com.formdev.flatlaf.FlatClientProperties;
import org.cloudburstmc.protocol.bedrock.codec.BedrockPacketDefinition;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.proxypass.ProxyPass;
import org.cloudburstmc.proxypass.ui.components.swing.Listeners;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.*;
import java.util.List;

/**
 * A searchable checklist of the packets ProxyPass knows.
 */
public class PacketSelectListComponent extends JPanel {

    private final List<Item> items = new ArrayList<>();
    private final DefaultListModel<Item> shown = new DefaultListModel<>();
    private final JList<Item> list = new JList<>(this.shown);
    private final JTextField search = new JTextField();
    private final Runnable onChange;

    public PacketSelectListComponent(Set<String> ticked, Runnable onChange) {
        super(new BorderLayout(0, 4));
        this.onChange = onChange;

        for (Class<? extends BedrockPacket> packet : packetClasses()) {
            this.items.add(new Item(packet, ticked.contains(packet.getSimpleName())));
        }

        this.items.sort(Comparator.comparing(item -> !item.ticked));

        this.search.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "Search packets");
        this.search.putClientProperty(FlatClientProperties.TEXT_FIELD_SHOW_CLEAR_BUTTON, true);
        Listeners.onTextChange(this.search, this::refresh);

        JButton all = new JButton("All");
        all.setToolTipText("Tick every packet the search shows");
        all.addActionListener(ignored -> this.setShownTicked(true));

        JButton none = new JButton("None");
        none.setToolTipText("Untick every packet the search shows");
        none.addActionListener(ignored -> this.setShownTicked(false));

        JPanel buttons = new JPanel(new GridLayout(1, 2, 4, 0));
        buttons.add(all);
        buttons.add(none);

        JPanel top = new JPanel(new BorderLayout(4, 0));
        top.add(this.search, BorderLayout.CENTER);
        top.add(buttons, BorderLayout.EAST);
        this.add(top, BorderLayout.NORTH);

        this.list.setCellRenderer(new CheckRenderer());
        this.list.setVisibleRowCount(12);
        this.list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                JList<Item> list = PacketSelectListComponent.this.list;
                int index = list.locationToIndex(e.getPoint());
                if (index >= 0 && list.getCellBounds(index, index).contains(e.getPoint())) {
                    Item item = PacketSelectListComponent.this.shown.get(index);
                    item.ticked = !item.ticked;
                    PacketSelectListComponent.this.list.repaint();
                    PacketSelectListComponent.this.onChange.run();
                }
            }
        });
        this.add(new JScrollPane(this.list), BorderLayout.CENTER);

        this.refresh();
    }

    public Set<Class<? extends BedrockPacket>> getSelectedPackets() {
        Set<Class<? extends BedrockPacket>> ticked = new HashSet<>();
        for (Item item : this.items) {
            if (item.ticked) {
                ticked.add(item.packet);
            }
        }

        return Collections.unmodifiableSet(ticked);
    }

    static List<Class<? extends BedrockPacket>> packetClasses() {
        Set<Class<? extends BedrockPacket>> classes = new HashSet<>();
        for (int id = 0; id < 1024; id++) {
            BedrockPacketDefinition<? extends BedrockPacket> definition = ProxyPass.CODEC.getPacketDefinition(id);
            if (definition != null) {
                classes.add(definition.getFactory().get().getClass());
            }
        }

        return classes.stream().sorted(Comparator.comparing(Class::getSimpleName)).toList();
    }

    private void setShownTicked(boolean ticked) {
        for (int i = 0; i < this.shown.size(); i++) {
            this.shown.get(i).ticked = ticked;
        }

        this.list.repaint();
        this.onChange.run();
    }

    private void refresh() {
        String query = this.search.getText().trim().toLowerCase(Locale.ROOT);

        this.shown.clear();
        for (Item item : this.items) {
            if (query.isEmpty() || item.packet.getSimpleName().toLowerCase(Locale.ROOT).contains(query)) {
                this.shown.addElement(item);
            }
        }
    }

    private static final class Item {

        final Class<? extends BedrockPacket> packet;

        boolean ticked;

        Item(Class<? extends BedrockPacket> packet, boolean ticked) {
            this.packet = packet;
            this.ticked = ticked;
        }
    }

    private static final class CheckRenderer extends JCheckBox implements ListCellRenderer<Item> {

        @Override
        public Component getListCellRendererComponent(JList<? extends Item> list, Item item, int index, boolean selected, boolean focused) {
            this.setText(item.packet.getSimpleName());
            this.setSelected(item.ticked);
            this.setOpaque(true);
            this.setBackground(selected ? list.getSelectionBackground() : list.getBackground());
            this.setForeground(selected ? list.getSelectionForeground() : list.getForeground());

            return this;
        }
    }
}
