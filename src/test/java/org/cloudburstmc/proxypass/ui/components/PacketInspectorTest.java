package org.cloudburstmc.proxypass.ui.components;

import org.cloudburstmc.proxypass.capture.CapturedPacket;
import org.junit.jupiter.api.Test;

import javax.swing.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PacketInspectorTest {

    private static final Instant START = Instant.parse("2026-11-28T00:00:00Z");

    @Test
    void showsTheBytesAsOffsetHexAndText() {
        PacketInspector inspector = new PacketInspector(START);
        byte[] bytes = "Hello, ProxyPass!".getBytes(StandardCharsets.US_ASCII);
        CapturedPacket packet = new CapturedPacket(START, CapturedPacket.Direction.CLIENT_BOUND, 9, "TextPacket",
                bytes, "{}", false);

        inspector.show(new PacketTable.Row(1, packet));

        assertEquals("""
                00000000  48 65 6C 6C 6F 2C 20 50  72 6F 78 79 50 61 73 73  |Hello, ProxyPass|
                00000010  21                                                |!|
                """, Components.find(inspector, JTextArea.class).getText());
    }
}
