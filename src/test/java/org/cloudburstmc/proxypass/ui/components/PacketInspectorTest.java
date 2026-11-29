package org.cloudburstmc.proxypass.ui.components;

import com.formdev.flatlaf.FlatClientProperties;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.proxypass.capture.CapturedPacket;
import org.junit.jupiter.api.Test;

import javax.swing.*;
import java.awt.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class PacketInspectorTest {

    private static final Instant START = Instant.parse("2026-11-28T00:00:00Z");

    @Test
    void distinguishesTheDeclaredRecipientFromTheCaptureDirection() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            PacketInspector inspector = new PacketInspector(START, () -> {});
            CapturedPacket.Observation observation =
                    new CapturedPacket.Observation(CapturedPacket.Stage.ENCODED, 7, 1, 2, PacketRecipient.BOTH, true);
            CapturedPacket packet = new CapturedPacket(START, CapturedPacket.Direction.CLIENT_BOUND,
                    9, "TextPacket", new byte[0], null, false, observation);
            inspector.show(new PacketTable.Row(1, packet));

            assertTrue(labels(inspector).anyMatch(label -> label.contains("Server to client")));
            assertTrue(labels(inspector).anyMatch(label -> label.equals("Encoded for send · Reception #7")));
            assertTrue(labels(inspector).anyMatch(label -> label.equals("Subclient 1 → 2 · Declared recipient: BOTH")));
            assertTrue(Components.find(inspector, JTextArea.class).getText().startsWith("Forwarded as raw bytes."));
            assertFalse(copyJsonButton(inspector).isEnabled());

            CapturedPacket received = new CapturedPacket(
                    START, CapturedPacket.Direction.CLIENT_BOUND, 9, "TextPacket", new byte[0], "{}", false
            );
            inspector.show(new PacketTable.Row(2, received));
            assertTrue(copyJsonButton(inspector).isEnabled());
        });
    }

    @Test
    void namesPacketsTheProxyMadeAndHidesTheStageWithoutStageData() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            PacketInspector inspector = new PacketInspector(START, () -> {});
            CapturedPacket.Observation made =
                    new CapturedPacket.Observation(CapturedPacket.Stage.ENCODED, 0, 0, 0, PacketRecipient.SERVER, false);
            inspector.show(new PacketTable.Row(1, new CapturedPacket(START, CapturedPacket.Direction.SERVER_BOUND,
                    193, "RequestNetworkSettingsPacket", new byte[0], "{}", false, made)));
            assertTrue(labels(inspector).anyMatch(label -> label.equals("Encoded for send · Made by ProxyPass")));

            JButton related = findButton(inspector, "Next related");
            assertNotNull(related);
            assertTrue(related.getParent().isVisible());

            inspector.show(new PacketTable.Row(2, new CapturedPacket(START, CapturedPacket.Direction.CLIENT_BOUND,
                    9, "TextPacket", new byte[0], "{}", false)));
            assertFalse(related.getParent().isVisible(), "no stage line without stage data");
        });
    }

    private static JButton findButton(Container root, String text) {
        for (Component child : root.getComponents()) {
            if (child instanceof JButton button && text.equals(button.getText())) {
                return button;
            }

            if (child instanceof Container container) {
                JButton found = findButton(container, text);
                if (found != null) {
                    return found;
                }
            }
        }

        return null;
    }

    @Test
    void showsTheBytesAsOffsetHexAndText() {
        PacketInspector inspector = new PacketInspector(START, () -> {});
        byte[] bytes = "Hello, ProxyPass!".getBytes(StandardCharsets.US_ASCII);
        CapturedPacket packet = new CapturedPacket(START, CapturedPacket.Direction.CLIENT_BOUND, 9, "TextPacket",
                bytes, "{}", false);

        inspector.show(new PacketTable.Row(1, packet));

        JTabbedPane tabs = Components.find(inspector, JTabbedPane.class);
        JTextArea hex = (JTextArea) ((JScrollPane) tabs.getComponentAt(1)).getViewport().getView();
        assertEquals("""
                00000000  48 65 6C 6C 6F 2C 20 50  72 6F 78 79 50 61 73 73  |Hello, ProxyPass|
                00000010  21                                                |!|
                """, hex.getText());
    }

    private static JButton copyJsonButton(PacketInspector inspector) {
        JTabbedPane tabs = Components.find(inspector, JTabbedPane.class);
        JPanel trailing = (JPanel) tabs.getClientProperty(FlatClientProperties.TABBED_PANE_TRAILING_COMPONENT);
        JToolBar actions = Components.find(trailing, JToolBar.class);
        return Stream.of(actions.getComponents())
                .filter(JButton.class::isInstance)
                .map(JButton.class::cast)
                .filter(button -> "Copy JSON".equals(button.getText()))
                .findFirst()
                .orElseThrow();
    }

    private static Stream<String> labels(Component component) {
        if (component instanceof JLabel label) {
            return Stream.of(label.getText());
        }
        return component instanceof Container container ? Stream.of(container.getComponents())
                .flatMap(PacketInspectorTest::labels) : Stream.empty();
    }
}
