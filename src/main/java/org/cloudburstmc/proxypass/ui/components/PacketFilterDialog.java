package org.cloudburstmc.proxypass.ui.components;


import javax.swing.*;
import java.awt.*;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Picks which packet types a session view hides or shows. Changes apply as they are made.
 */
public class PacketFilterDialog extends JDialog {

    public PacketFilterDialog(Window owner, Selection current, Consumer<Selection> onChange) {
        super(owner, "Packet types", ModalityType.MODELESS);

        JRadioButton hide = new JRadioButton("Hide ticked packets", !current.onlyThese());
        JRadioButton only = new JRadioButton("Show only ticked packets", current.onlyThese());
        ButtonGroup mode = new ButtonGroup();
        mode.add(hide);
        mode.add(only);

        PacketSelectListComponent[] list = new PacketSelectListComponent[1];
        Runnable apply = () -> {
            Set<String> types = list[0].getSelectedPackets().stream()
                    .map(Class::getSimpleName)
                    .collect(Collectors.toUnmodifiableSet());
            onChange.accept(new Selection(types, only.isSelected()));
        };
        list[0] = new PacketSelectListComponent(current.types(), apply);

        hide.addActionListener(ignored -> apply.run());
        only.addActionListener(ignored -> apply.run());

        JPanel modes = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        modes.add(hide);
        modes.add(only);

        JButton close = new JButton("Done");
        close.addActionListener(ignored -> this.dispose());

        JPanel bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        bottom.add(close);

        JPanel content = new JPanel(new BorderLayout(0, 8));
        content.setBorder(BorderFactory.createEmptyBorder(10, 10, 6, 10));
        content.add(modes, BorderLayout.NORTH);
        content.add(list[0], BorderLayout.CENTER);
        content.add(bottom, BorderLayout.SOUTH);

        this.setContentPane(content);
        this.getRootPane().setDefaultButton(close);

        this.setSize(420, 560);
        this.setLocationRelativeTo(owner);
    }

    /**
     * @param types     The ticked packet names
     * @param onlyThese Whether only the ticked types are shown, instead of hidden
     */
    public record Selection(Set<String> types, boolean onlyThese) {
    }
}
