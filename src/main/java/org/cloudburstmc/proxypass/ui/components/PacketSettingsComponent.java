package org.cloudburstmc.proxypass.ui.components;

import com.formdev.flatlaf.FlatClientProperties;
import org.cloudburstmc.proxypass.Configuration;
import org.cloudburstmc.proxypass.ui.Theme;

import javax.swing.*;
import java.awt.*;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Proxy-wide packet settings and debug overlays.
 */
public class PacketSettingsComponent extends JPanel {

    public PacketSettingsComponent(Configuration.PacketSettings packets, Runnable onChange) {
        super(new BorderLayout(0, 12));
        this.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));

        JCheckBox chunkBorders = new JCheckBox("Show chunk borders", packets.isChunkBorders());
        chunkBorders.addActionListener(ignored -> {
            packets.setChunkBorders(chunkBorders.isSelected());
            onChange.run();
        });
        chunkBorders.setAlignmentX(LEFT_ALIGNMENT);

        JCheckBox entityBoxes = new JCheckBox("Show entity boxes", packets.isEntityBoxes());
        entityBoxes.addActionListener(ignored -> {
            packets.setEntityBoxes(entityBoxes.isSelected());
            onChange.run();
        });
        entityBoxes.setAlignmentX(LEFT_ALIGNMENT);

        JCheckBox ignorePacks = new JCheckBox("Ignore resource packs", packets.isIgnoreResourcePacks());
        ignorePacks.addActionListener(ignored -> {
            packets.setIgnoreResourcePacks(ignorePacks.isSelected());
            onChange.run();
        });
        ignorePacks.setAlignmentX(LEFT_ALIGNMENT);

        JCheckBox noCache = new JCheckBox("Disable client cache", !packets.isClientCache());
        noCache.addActionListener(ignored -> {
            packets.setClientCache(!noCache.isSelected());
            onChange.run();
        });
        noCache.setAlignmentX(LEFT_ALIGNMENT);

        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.add(section("Live overlay"));
        top.add(chunkBorders);
        top.add(help(24, "Show each player's current chunk and subchunk, including players already connected."));
        top.add(Box.createVerticalStrut(8));
        top.add(entityBoxes);
        top.add(help(24, "Box each nearby entity, labelled with its type and runtime ID."));
        top.add(Box.createVerticalStrut(12));
        top.add(section("New connections"));
        top.add(ignorePacks);
        top.add(help(24, "Join without downloading the server's packs."));
        top.add(Box.createVerticalStrut(8));
        top.add(noCache);
        top.add(help(24, "Send full chunk data instead of cache IDs."));

        JPanel lists = new JPanel(new GridLayout(1, 2, 24, 0));
        lists.add(list("Blocked packets",
                "Dropped in both directions and struck through in the session view.",
                packets.getBlocked(), blocked -> {
                    packets.setBlocked(blocked);
                    onChange.run();
                }));
        lists.add(list("Hidden packets",
                "Forwarded normally and hidden from captures and logs.",
                packets.getHidden(), hidden -> {
                    packets.setHidden(hidden);
                    onChange.run();
                }));

        this.add(top, BorderLayout.NORTH);
        this.add(lists, BorderLayout.CENTER);
    }

    private static JLabel section(String title) {
        JLabel heading = new JLabel(title);
        heading.putClientProperty(FlatClientProperties.STYLE_CLASS, "h4");
        heading.setAlignmentX(LEFT_ALIGNMENT);
        return heading;
    }

    private static JComponent list(String title, String description, Set<String> ticked, Consumer<Set<String>> onChange) {
        JLabel heading = section(heading(title, ticked.size()));

        JPanel labels = new JPanel(new BorderLayout(0, 2));
        labels.add(heading, BorderLayout.NORTH);
        labels.add(help(0, description), BorderLayout.CENTER);

        PacketSelectListComponent[] list = new PacketSelectListComponent[1];
        list[0] = new PacketSelectListComponent(ticked, () -> {
            Set<String> names = list[0].getSelectedPackets().stream()
                    .map(Class::getSimpleName)
                    .collect(Collectors.toUnmodifiableSet());
            heading.setText(heading(title, names.size()));
            onChange.accept(names);
        });

        JPanel panel = new JPanel(new BorderLayout(0, 8));
        panel.add(labels, BorderLayout.NORTH);
        panel.add(list[0], BorderLayout.CENTER);

        return panel;
    }

    private static String heading(String title, int ticked) {
        return ticked == 0 ? title : "%s (%d)".formatted(title, ticked);
    }

    private static JLabel help(int indent, String text) {
        JLabel label = new JLabel("<html>" + text + "</html>");
        label.setForeground(Theme.muted());
        label.setBorder(BorderFactory.createEmptyBorder(2, indent, 0, 0));
        label.setAlignmentX(LEFT_ALIGNMENT);
        return label;
    }
}
