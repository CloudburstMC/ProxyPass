package org.cloudburstmc.proxypass.ui.components;

import org.cloudburstmc.proxypass.Configuration;
import org.cloudburstmc.proxypass.capture.CaptureHeader;
import org.cloudburstmc.proxypass.capture.CapturedPacket;
import org.junit.jupiter.api.Test;

import javax.swing.*;
import java.awt.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class SessionViewTest {

    private static final Instant START = Instant.parse("2026-11-28T00:00:00Z");

    @Test
    void filtersStagesAndJumpsBetweenRelatedRows() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            CaptureHeader header = new CaptureHeader("Tester", "", "1.26.60", 2225, START);
            SessionView view = new SessionView(header, null, () -> {});
            PacketTable table = Components.find(view, PacketTable.class);

            CapturedPacket received = packet(
                    "UpdatePlayerGameTypePacket", CapturedPacket.Direction.CLIENT_BOUND, CapturedPacket.Stage.RECEIVED
            );
            CapturedPacket encoded = packet(
                    "SetPlayerGameTypePacket", CapturedPacket.Direction.CLIENT_BOUND, CapturedPacket.Stage.ENCODED
            );
            view.add(received);
            view.add(encoded);
            view.add(packet("TextPacket", CapturedPacket.Direction.SERVER_BOUND, null));

            JButton related = components(view)
                    .filter(JButton.class::isInstance)
                    .map(JButton.class::cast)
                    .filter(button -> "Next related".equals(button.getText()))
                    .findFirst()
                    .orElseThrow();
            table.setRowSelectionInterval(0, 0);
            assertTrue(related.isEnabled());
            related.doClick();
            assertSame(encoded, table.selected().packet());

            combo(view, "Capture stage").setSelectedIndex(2);
            assertEquals(1, table.shownCount());
            assertSame(encoded, table.selected().packet());
            assertFalse(related.isEnabled());

            combo(view, "Packet direction").setSelectedIndex(2);
            assertEquals(0, table.shownCount());
            combo(view, "Capture stage").setSelectedIndex(0);
            assertEquals(1, table.shownCount());
            assertEquals("—", table.getValueAt(0, 4));
        });
    }

    @Test
    void togglesChunkBordersInProxyWideSettings() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Configuration.PacketSettings packets = new Configuration.PacketSettings();
            List<Boolean> changes = new ArrayList<>();
            PacketSettingsComponent settings = new PacketSettingsComponent(packets,
                    () -> changes.add(packets.isChunkBorders()));
            JCheckBox toggle = components(settings)
                    .filter(JCheckBox.class::isInstance)
                    .map(JCheckBox.class::cast)
                    .filter(box -> "Show chunk borders".equals(box.getText()))
                    .findFirst()
                    .orElseThrow();

            assertFalse(toggle.isSelected());
            toggle.doClick(0);
            assertTrue(packets.isChunkBorders());
            toggle.doClick(0);
            assertFalse(packets.isChunkBorders());
            assertEquals(List.of(true, false), changes);

            packets.setChunkBorders(true);
            PacketSettingsComponent restored = new PacketSettingsComponent(packets, () -> {});
            assertTrue(Components.find(restored, JCheckBox.class).isSelected());
        });
    }

    private static JComboBox<?> combo(SessionView view, String name) {
        return components(view)
                .filter(JComboBox.class::isInstance)
                .map(JComboBox.class::cast)
                .filter(box -> name.equals(box.getAccessibleContext().getAccessibleName()))
                .findFirst()
                .orElseThrow();
    }

    private static Stream<Component> components(Container parent) {
        return Stream.of(parent.getComponents()).flatMap(component -> component instanceof Container container
                ? Stream.concat(Stream.of(component), components(container)) : Stream.of(component));
    }

    private static CapturedPacket packet(String name, CapturedPacket.Direction direction, CapturedPacket.Stage stage) {
        CapturedPacket.Observation observation = stage == null
                ? null : new CapturedPacket.Observation(stage, 21, 0, 0, null, false);
        return new CapturedPacket(START, direction, 1, name, new byte[2], "{}", false, observation);
    }
}
