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
 * What the proxy does with packets, for every session at once and as soon as it is changed: which
 * it drops, which it leaves out of logs and the UI, and whether it hides resource packs.
 */
public class PacketSettingsComponent extends JPanel {

    public PacketSettingsComponent(Configuration.PacketSettings packets, Runnable onChange) {
        super(new BorderLayout(0, 12));
        this.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));

        JCheckBox ignorePacks = new JCheckBox("Ignore resource packs", packets.isIgnoreResourcePacks());
        ignorePacks.addActionListener(ignored -> {
            packets.setIgnoreResourcePacks(ignorePacks.isSelected());
            onChange.run();
        });
        ignorePacks.setAlignmentX(LEFT_ALIGNMENT);

        JCheckBox noCache = new JCheckBox("Turn off the client cache", !packets.isClientCache());
        noCache.addActionListener(ignored -> {
            packets.setClientCache(!noCache.isSelected());
            onChange.run();
        });
        noCache.setAlignmentX(LEFT_ALIGNMENT);

        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.add(ignorePacks);
        top.add(help(24, "Players who join from now on are not offered the server's resource and behavior packs, and the server is told they already have them."));
        top.add(Box.createVerticalStrut(8));
        top.add(noCache);
        top.add(help(24, "Players who join from now on get whole chunks from the server instead of cache IDs."));

        JPanel lists = new JPanel(new GridLayout(1, 2, 24, 0));
        lists.add(list("Blocked packets",
                "Dropped in both directions, so neither the client nor the server receives them. "
                        + "Sessions show them struck through.",
                packets.getBlocked(), blocked -> {
                    packets.setBlocked(blocked);
                    onChange.run();
                }));
        lists.add(list("Hidden packets",
                "Still passed on, but left out of session logs and the sessions here. "
                        + "For packets sent many times a second.",
                packets.getHidden(), hidden -> {
                    packets.setHidden(hidden);
                    onChange.run();
                }));

        this.add(top, BorderLayout.NORTH);
        this.add(lists, BorderLayout.CENTER);
    }

    private static JComponent list(String title, String description, Set<String> ticked, Consumer<Set<String>> onChange) {
        JLabel heading = new JLabel(heading(title, ticked.size()));
        heading.putClientProperty(FlatClientProperties.STYLE_CLASS, "h4");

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
