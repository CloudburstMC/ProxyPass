package org.cloudburstmc.proxypass.network.bedrock.overlay;

import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.protocol.bedrock.data.debugshape.DebugBox;
import org.cloudburstmc.protocol.bedrock.data.debugshape.DebugShape;
import org.cloudburstmc.protocol.bedrock.packet.DebugDrawerPacket;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DebugDrawerTest {

    @Test
    void sendsChangesTogetherOnFlush() {
        List<DebugDrawerPacket> packets = new ArrayList<>();
        DebugDrawer drawer = new DebugDrawer(packets::add);

        drawer.draw("a", box(0));
        drawer.draw("b", box(0));
        assertTrue(packets.isEmpty(), "nothing is sent before a flush");

        drawer.flush();
        assertEquals(1, packets.size());
        assertEquals(2, packets.getFirst().getShapes().size());

        drawer.flush();
        assertEquals(1, packets.size(), "an empty flush sends nothing");
    }

    @Test
    void keepsTheIdOfAKeyAndRemovesByIt() {
        List<DebugDrawerPacket> packets = new ArrayList<>();
        DebugDrawer drawer = new DebugDrawer(packets::add);

        drawer.draw("a", box(0));
        drawer.draw("b", box(0));
        drawer.flush();
        long a = packets.getFirst().getShapes().get(0).getId();
        long b = packets.getFirst().getShapes().get(1).getId();
        assertNotEquals(a, b);

        drawer.draw("a", box(0));
        drawer.flush();
        assertEquals(a, packets.getLast().getShapes().getFirst().getId(), "redrawing keeps the shape");

        drawer.remove("a");
        drawer.remove("never drawn");
        drawer.flush();
        DebugShape removed = packets.getLast().getShapes().getFirst();
        assertEquals(1, packets.getLast().getShapes().size());
        assertEquals(a, removed.getId());
        assertNull(removed.getType(), "a shape without a type removes it");
        assertFalse(drawer.isDrawn("a"));
        assertTrue(drawer.isDrawn("b"));
    }

    @Test
    void redrawingInAnotherDimensionRemovesItFromTheFirst() {
        List<DebugDrawerPacket> packets = new ArrayList<>();
        DebugDrawer drawer = new DebugDrawer(packets::add);
        drawer.draw("a", box(0));
        drawer.flush();

        drawer.draw("a", box(1));
        drawer.flush();

        List<DebugShape> shapes = packets.getLast().getShapes();
        assertEquals(2, shapes.size());
        assertNull(shapes.get(0).getType());
        assertEquals(0, shapes.get(0).getDimension());
        assertEquals(1, shapes.get(1).getDimension());
        assertEquals(shapes.get(0).getId(), shapes.get(1).getId());
    }

    @Test
    void removesWhatTheKeysMatch() {
        List<DebugDrawerPacket> packets = new ArrayList<>();
        DebugDrawer drawer = new DebugDrawer(packets::add);
        drawer.draw("entity 1", box(0));
        drawer.draw("entity 2", box(0));
        drawer.draw("chunk", box(0));

        drawer.removeIf(key -> key.toString().startsWith("entity"));

        assertFalse(drawer.isDrawn("entity 1"));
        assertFalse(drawer.isDrawn("entity 2"));
        assertTrue(drawer.isDrawn("chunk"));
    }

    private static DebugBox box(int dimension) {
        DebugBox box = new DebugBox();
        box.setDimension(dimension);
        box.setPosition(Vector3f.ZERO);
        box.setBoxBounds(Vector3f.ONE);
        return box;
    }
}
