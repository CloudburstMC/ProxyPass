package org.cloudburstmc.proxypass.ui.components;

import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import org.junit.jupiter.api.Test;

import javax.swing.*;
import java.awt.*;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PacketSelectListComponentTest {

    @Test
    void listsEveryPacketByName() {
        List<Class<? extends BedrockPacket>> packets = PacketSelectListComponent.packetClasses();

        assertTrue(packets.size() > 100, "only " + packets.size() + " packets");
        assertTrue(packets.contains(LoginPacket.class));
        assertEquals(packets.stream().sorted(Comparator.comparing(Class::getSimpleName)).toList(), packets);
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void listsTickedPacketsFirst() {
        PacketSelectListComponent component = new PacketSelectListComponent(Set.of("TextPacket"), () -> {});
        JList list = Components.find(component, JList.class);

        Component first = list.getCellRenderer()
                .getListCellRendererComponent(list, list.getModel().getElementAt(0), 0, false, false);

        assertEquals("TextPacket", ((JCheckBox) first).getText());
    }
}
