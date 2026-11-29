package org.cloudburstmc.proxypass.network.bedrock.overlay;

import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.protocol.bedrock.data.debugshape.DebugBox;
import org.cloudburstmc.protocol.bedrock.data.debugshape.DebugShape;
import org.cloudburstmc.protocol.bedrock.data.debugshape.DebugText;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes;
import org.cloudburstmc.protocol.bedrock.packet.*;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EntityBoxesTest {

    private static final long LOCAL_PLAYER = 1;

    @Test
    void boxesAndLabelsAnEntityAttachedToIt() {
        List<DebugDrawerPacket> packets = new ArrayList<>();
        EntityBoxes boxes = enabled(packets);

        boxes.observeClientBound(zombie(-5, 42, 0.6f, 1.9f));

        List<DebugShape> shapes = packets.getLast().getShapes();
        DebugBox box = (DebugBox) shapes.get(0);
        DebugText label = (DebugText) shapes.get(1);
        assertEquals(-5L, box.getAttachedToEntityId(), "attached by unique ID");
        assertEquals(Vector3f.from(0.6f, 1.9f, 0.6f), box.getBoxBounds());
        assertEquals(Vector3f.from(0, 0.95f, 0), box.getPosition(), "centred on the entity, as an offset");
        assertEquals("zombie\n#42", label.getText());
        assertEquals(-5L, label.getAttachedToEntityId());
        assertTrue(label.isDepthTest(), "the label hides behind blocks");
        assertNotNull(box.getMaximumRenderDistance());
    }

    @Test
    void resizesWithTheEntitysDataAndErasesItOnRemoval() {
        List<DebugDrawerPacket> packets = new ArrayList<>();
        EntityBoxes boxes = enabled(packets);
        boxes.observeClientBound(zombie(-5, 42, 0.6f, 1.9f));
        long boxId = packets.getLast().getShapes().getFirst().getId();

        SetEntityDataPacket data = new SetEntityDataPacket();
        data.setRuntimeEntityId(42);
        data.getMetadata().put(EntityDataTypes.SCALE, 2f);
        boxes.observeClientBound(data);
        DebugBox scaled = (DebugBox) packets.getLast().getShapes().getFirst();
        assertEquals(boxId, scaled.getId(), "the same box, redrawn");
        assertEquals(Vector3f.from(1.2f, 3.8f, 1.2f), scaled.getBoxBounds(), "scale applies to the kept size");

        RemoveEntityPacket remove = new RemoveEntityPacket();
        remove.setUniqueEntityId(-5);
        boxes.observeClientBound(remove);
        List<DebugShape> removed = packets.getLast().getShapes();
        assertEquals(2, removed.size());
        assertTrue(removed.stream().allMatch(shape -> shape.getType() == null));
        assertEquals(boxId, removed.getFirst().getId());
    }

    @Test
    void drawsWhatItTrackedWhenTurnedOnAndErasesItWhenOff() {
        List<DebugDrawerPacket> packets = new ArrayList<>();
        EntityBoxes boxes = new EntityBoxes(Runnable::run, new DebugDrawer(packets::add));
        boxes.observeClientBound(start(0));
        boxes.observeClientBound(zombie(-5, 42, 0.6f, 1.9f));
        assertTrue(packets.isEmpty(), "nothing is drawn while off");

        boxes.setEnabled(true);
        assertEquals(2, packets.getLast().getShapes().size());

        boxes.setEnabled(false);
        assertTrue(packets.getLast().getShapes().stream().allMatch(shape -> shape.getType() == null));
    }

    @Test
    void skipsTheLocalPlayerAndClearsOnDimensionChange() {
        List<DebugDrawerPacket> packets = new ArrayList<>();
        EntityBoxes boxes = enabled(packets);

        AddPlayerPacket self = new AddPlayerPacket();
        self.setUniqueEntityId(-1);
        self.setRuntimeEntityId(LOCAL_PLAYER);
        self.setUsername("Steve");
        boxes.observeClientBound(self);
        assertTrue(packets.isEmpty(), "the local player gets no box");

        boxes.observeClientBound(zombie(-5, 42, 0.6f, 1.9f));
        ChangeDimensionPacket change = new ChangeDimensionPacket();
        change.setDimension(1);
        change.setPosition(Vector3f.ZERO);
        boxes.observeClientBound(change);
        assertTrue(packets.getLast().getShapes().stream().allMatch(shape -> shape.getType() == null));

        boxes.observeClientBound(zombie(-6, 43, 0.6f, 1.9f));
        assertEquals(1, packets.getLast().getShapes().getFirst().getDimension(), "drawn in the new dimension");
    }

    private static EntityBoxes enabled(List<DebugDrawerPacket> packets) {
        EntityBoxes boxes = new EntityBoxes(Runnable::run, new DebugDrawer(packets::add));
        boxes.observeClientBound(start(0));
        boxes.setEnabled(true);
        return boxes;
    }

    private static StartGamePacket start(int dimension) {
        StartGamePacket start = new StartGamePacket();
        start.setRuntimeEntityId(LOCAL_PLAYER);
        start.setDimensionId(dimension);
        return start;
    }

    private static AddEntityPacket zombie(long uniqueId, long runtimeId, float width, float height) {
        AddEntityPacket add = new AddEntityPacket();
        add.setUniqueEntityId(uniqueId);
        add.setRuntimeEntityId(runtimeId);
        add.setIdentifier("minecraft:zombie");
        EntityDataMap metadata = add.getMetadata();
        metadata.put(EntityDataTypes.WIDTH, width);
        metadata.put(EntityDataTypes.HEIGHT, height);
        return add;
    }
}
