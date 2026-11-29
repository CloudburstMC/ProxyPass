package org.cloudburstmc.proxypass.ui.components;

import org.cloudburstmc.proxypass.capture.CapturedPacket;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.*;
import java.awt.font.TextAttribute;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PacketTableTest {

    private static final Instant START = Instant.parse("2026-11-28T00:00:00Z");

    @Test
    void listsPacketsInTheOrderTheyPassedAndNumbersThemAll() {
        PacketTable table = new PacketTable(START);
        table.setFilter(p -> p.bytes().length < 100);
        table.add(packet("LoginPacket", 10, 5));
        table.add(packet("TextPacket", 500, 1250));
        table.add(packet("TextPacket", 20, 61_007));

        assertEquals(3, table.heldCount());
        assertEquals(2, table.shownCount());
        assertEquals("LoginPacket", table.getValueAt(0, 3));
        assertEquals("S → C", table.getValueAt(0, 2));
        assertEquals(3, table.getValueAt(1, 0), "numbers count filtered packets too");
        assertEquals("61.007", table.getValueAt(1, 1));
        assertEquals("20 B", table.getValueAt(1, 6));
    }

    @Test
    void marksBlockedPackets() {
        PacketTable table = new PacketTable(START);
        table.add(new CapturedPacket(START, CapturedPacket.Direction.SERVER_BOUND, 1, "TextPacket",
                new byte[1], "{}", true));

        assertEquals("TextPacket", table.getValueAt(0, 3));
        assertEquals("C → S", table.getValueAt(0, 2));

        Component name = table.prepareRenderer(table.getCellRenderer(0, 3), 0, 3);
        Map<TextAttribute, ?> attributes = name.getFont().getAttributes();
        assertEquals(TextAttribute.STRIKETHROUGH_ON, attributes.get(TextAttribute.STRIKETHROUGH));
    }

    @Test
    void followsUntilAPacketIsSelected() {
        PacketTable table = new PacketTable(START);
        table.add(packet("LoginPacket", 10, 0));
        assertTrue(table.isFollowing());

        table.setRowSelectionInterval(0, 0);
        assertFalse(table.isFollowing(), "reading a packet stops the list from moving");

        table.followNewest();
        assertTrue(table.isFollowing());
        assertNull(table.selected());
    }

    @Test
    void refilteringKeepsTheSelectedPacket() {
        PacketTable table = new PacketTable(START);
        CapturedPacket text = packet("TextPacket", 500, 0);
        table.add(packet("LoginPacket", 10, 0));
        table.add(text);
        table.setRowSelectionInterval(1, 1);

        table.setFilter(p -> p.name().equals("TextPacket"));

        assertEquals(1, table.shownCount());
        PacketTable.Row selected = table.selected();
        assertNotNull(selected, "the selection was lost");
        assertSame(text, selected.packet());
    }

    @Test
    void dropsTheOldestPacketsPastTheLimit() {
        PacketTable table = new PacketTable(START);
        int total = PacketTable.MAX_PACKETS + PacketTable.MAX_PACKETS / 10 + 1;
        for (int i = 0; i < total; i++) {
            table.add(packet("TextPacket", 1, i));
        }

        assertEquals(PacketTable.MAX_PACKETS, table.heldCount());
        assertEquals(total - PacketTable.MAX_PACKETS, table.droppedCount());
        assertEquals(total - PacketTable.MAX_PACKETS + 1, table.getValueAt(0, 0),
                "the oldest kept keeps its number");
        assertEquals(total, table.getValueAt(table.getRowCount() - 1, 0));
    }

    @Test
    void addsManyAtOnceKeepingTheNewest() {
        PacketTable table = new PacketTable(START);
        List<CapturedPacket> packets = new ArrayList<>();
        int total = PacketTable.MAX_PACKETS + 5;
        for (int i = 0; i < total; i++) {
            packets.add(packet("TextPacket", 1, i));
        }

        table.addAll(0, packets);

        assertEquals(PacketTable.MAX_PACKETS, table.heldCount());
        assertEquals(5, table.droppedCount());
        assertEquals(6, table.getValueAt(0, 0), "numbered as if added one by one");
    }

    @Test
    void numbersPacketsAfterTheOnesACaptureLeftOut() {
        PacketTable table = new PacketTable(START);

        table.addAll(900_000, List.of(packet("TextPacket", 1, 0)));

        assertEquals(900_001, table.getValueAt(0, 0));
        assertEquals(900_000, table.droppedCount());
    }

    @Test
    void clearForgetsEverything() {
        PacketTable table = new PacketTable(START);
        table.add(packet("LoginPacket", 10, 0));

        table.clear();

        assertEquals(0, table.heldCount());
        assertEquals(0, table.getRowCount());
        assertNull(table.selected());
    }

    @Test
    void cyclesThroughVisibleRelatedRecords() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            PacketTable table = new PacketTable(START);
            CapturedPacket received =
                    observation("UpdatePlayerGameTypePacket", CapturedPacket.Stage.RECEIVED, 21);
            CapturedPacket replacement =
                    observation("SetPlayerGameTypePacket", CapturedPacket.Stage.ENCODED, 21);
            CapturedPacket forwarded =
                    observation("UpdatePlayerGameTypePacket", CapturedPacket.Stage.ENCODED, 21);

            table.addAll(0, List.of(received, packet("TextPacket", 2, 0), replacement, forwarded));
            assertEquals("Received", table.getValueAt(0, 4));
            assertEquals("—", table.getValueAt(1, 4));
            assertEquals("Encoded", table.getValueAt(2, 4));

            table.setRowSelectionInterval(0, 0);
            table.selectNextRelated();
            assertSame(replacement, table.selected().packet());
            table.selectNextRelated();
            assertSame(forwarded, table.selected().packet());
            table.selectNextRelated();
            assertSame(received, table.selected().packet());

            table.setFilter(p -> p == received);
            assertFalse(table.hasRelatedSelection());
        });
    }

    private static CapturedPacket observation(String name, CapturedPacket.Stage stage, long correlation) {
        return new CapturedPacket(START, CapturedPacket.Direction.CLIENT_BOUND, 1, name, new byte[2], null, false,
                new CapturedPacket.Observation(stage, correlation, 0, 0, null, false));
    }

    private static CapturedPacket packet(String name, int size, long millis) {
        return new CapturedPacket(START.plusMillis(millis), CapturedPacket.Direction.CLIENT_BOUND, 1, name,
                new byte[size], "{}", false);
    }
}
