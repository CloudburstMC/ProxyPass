package org.cloudburstmc.proxypass.network.bedrock.overlay;

import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.protocol.bedrock.data.debugshape.DebugBox;
import org.cloudburstmc.protocol.bedrock.data.debugshape.DebugShape;
import org.cloudburstmc.protocol.bedrock.packet.DebugDrawerPacket;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.*;

class ChunkBordersTest {

    @Test
    void publicUpdatesRunOnTheSuppliedExecutor() {
        Queue<Runnable> tasks = new ArrayDeque<>();
        List<DebugDrawerPacket> packets = new ArrayList<>();
        ChunkBorders borders = new ChunkBorders(tasks::add, new DebugDrawer(packets::add));

        borders.start(1, 0, Vector3f.ZERO);
        borders.playerReady();
        borders.setEnabled(true);
        assertEquals(3, tasks.size());
        assertTrue(packets.isEmpty());

        while (!tasks.isEmpty()) {
            tasks.remove().run();
        }

        assertEquals(1, packets.size());
        assertEquals(2, packets.getFirst().getShapes().size());
    }

    @Test
    void updatesOnlyTheBoxesThatMovedAndClearsThemOnDisable() {
        List<DebugDrawerPacket> packets = new ArrayList<>();
        ChunkBorders borders = new ChunkBorders(Runnable::run, new DebugDrawer(packets::add));
        borders.start(7, 0, Vector3f.from(-0.25f, -0.25f, -16.25f));
        borders.setEnabled(true);
        assertTrue(packets.isEmpty());

        borders.playerReady();
        assertEquals(1, packets.size());
        DebugBox column = box(packets.getFirst(), 0);
        DebugBox subchunk = box(packets.getFirst(), 1);
        assertEquals(Vector3f.from(-8, 128, -24), column.getPosition());
        assertEquals(Vector3f.from(16, 384, 16), column.getBoxBounds());
        assertEquals(Vector3f.from(-8, -8, -24), subchunk.getPosition());

        borders.playerInput(Vector3f.from(-0.5f, -1, -17));
        borders.moveLocalPlayer(8, Vector3f.from(80, 80, 80));
        assertEquals(1, packets.size());
        borders.playerInput(Vector3f.from(-0.5f, 0, -17));
        assertEquals(1, packets.getLast().getShapes().size());
        assertEquals(Vector3f.from(-8, 8, -24), box(packets.getLast(), 0).getPosition());

        borders.moveLocalPlayer(7, Vector3f.from(0, 0, -16));
        assertEquals(2, packets.getLast().getShapes().size());
        assertEquals(Vector3f.from(8, 128, -8), box(packets.getLast(), 0).getPosition());

        borders.setEnabled(false);
        List<DebugShape> removed = packets.getLast().getShapes();
        assertEquals(List.of(column.getId(), subchunk.getId()), removed.stream().map(DebugShape::getId).toList());
        assertTrue(removed.stream().allMatch(shape -> shape.getType() == null));
        int count = packets.size();
        borders.playerInput(Vector3f.from(16, 20, 0));
        assertEquals(count, packets.size());
    }

    @Test
    void clearsTheOldDimensionAndUsesAdvertisedHeightForTheNewOne() {
        List<DebugDrawerPacket> packets = new ArrayList<>();
        ChunkBorders borders = new ChunkBorders(Runnable::run, new DebugDrawer(packets::add));
        borders.defineHeight(1, -8, 120);
        borders.start(7, 0, Vector3f.ZERO);
        borders.playerReady();
        borders.setEnabled(true);
        borders.changeDimension(1, Vector3f.from(0, 119, 0));

        assertEquals(2, packets.size());
        assertEquals(0, packets.getLast().getShapes().getFirst().getDimension());
        assertNull(packets.getLast().getShapes().getFirst().getType());

        borders.playerInput(Vector3f.from(0, 130, 0));
        assertEquals(3, packets.size());
        DebugBox column = box(packets.getLast(), 0);
        DebugBox subchunk = box(packets.getLast(), 1);
        assertEquals(1, column.getDimension());
        assertEquals(Vector3f.from(8, 56, 8), column.getPosition());
        assertEquals(128f, column.getBoxBounds().getY());
        assertEquals(Vector3f.from(8, 116, 8), subchunk.getPosition());
        assertEquals(8f, subchunk.getBoxBounds().getY());
    }

    private static DebugBox box(DebugDrawerPacket packet, int index) {
        return assertInstanceOf(DebugBox.class, packet.getShapes().get(index));
    }
}
