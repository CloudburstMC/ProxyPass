package org.cloudburstmc.proxypass.ui.components;

import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import org.junit.jupiter.api.Test;

import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PacketSelectListComponentTest {

    @Test
    void listsEveryPacketByName() {
        List<Class<? extends BedrockPacket>> packets = PacketSelectListComponent.packetClasses();

        assertTrue(packets.size() > 100, "only " + packets.size() + " packets");
        assertTrue(packets.contains(LoginPacket.class));
        assertEquals(packets.stream().sorted(Comparator.comparing(Class::getSimpleName)).toList(), packets);
    }
}
