package org.cloudburstmc.proxypass.network.bedrock.overlay;

import lombok.RequiredArgsConstructor;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.protocol.bedrock.data.debugshape.DebugBox;
import org.cloudburstmc.protocol.bedrock.data.debugshape.DebugShape;
import org.cloudburstmc.protocol.bedrock.data.debugshape.DebugText;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes;
import org.cloudburstmc.protocol.bedrock.packet.*;

import java.awt.*;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * Boxes each entity the player sees in game, labeled with its type and runtime ID. Updates run on the executor it
 * is given.
 */
@RequiredArgsConstructor
public final class EntityBoxes {

    private static final Color BOX_COLOR = new Color(0xFF8C6E);
    private static final Color LABEL_BACKGROUND = new Color(0, 0, 0, 0x80);
    private static final float RENDER_DISTANCE = 48;
    private static final float LABEL_GAP = 0.3f;

    private final Executor clientLoop;
    private final DebugDrawer drawer;
    private final Map<Long, Entity> entities = new HashMap<>();
    private final Map<Long, Long> uniqueIds = new HashMap<>();

    private boolean enabled;
    private Long localRuntimeId;
    private int dimension;

    public void setEnabled(boolean enabled) {
        this.clientLoop.execute(() -> {
            if (this.enabled == enabled) {
                return;
            }

            this.enabled = enabled;
            for (Entity entity : this.entities.values()) {
                if (enabled) {
                    this.draw(entity);
                } else {
                    this.erase(entity);
                }
            }

            this.drawer.flush();
        });
    }

    public void observeClientBound(BedrockPacket packet) {
        switch (packet) {
            case StartGamePacket start -> {
                long runtimeId = start.getRuntimeEntityId();
                int dimension = start.getDimensionId();
                this.clientLoop.execute(() -> {
                    this.localRuntimeId = runtimeId;
                    this.enterDimension(dimension);
                });
            }
            case ChangeDimensionPacket change -> {
                int dimension = change.getDimension();
                this.clientLoop.execute(() -> this.enterDimension(dimension));
            }
            case AddEntityPacket add -> this.add(add.getUniqueEntityId(), add.getRuntimeEntityId(), typeName(add.getIdentifier()), add.getMetadata());
            case AddPlayerPacket add -> this.add(add.getUniqueEntityId(), add.getRuntimeEntityId(), add.getUsername(), add.getMetadata());
            case AddItemEntityPacket add -> this.add(add.getUniqueEntityId(), add.getRuntimeEntityId(), "item", add.getMetadata());
            case SetEntityDataPacket data -> this.resize(data.getRuntimeEntityId(), data.getMetadata());
            case RemoveEntityPacket remove -> {
                long uniqueId = remove.getUniqueEntityId();
                this.clientLoop.execute(() -> this.remove(uniqueId));
            }
            default -> {
            }
        }
    }

    private void add(long uniqueId, long runtimeId, String name, EntityDataMap metadata) {
        Size size = Size.of(metadata, Size.DEFAULT);
        this.clientLoop.execute(() -> {
            if (this.localRuntimeId != null && this.localRuntimeId == runtimeId) {
                return;
            }

            Entity entity = new Entity(uniqueId, runtimeId, name, size);
            Entity replaced = this.entities.put(uniqueId, entity);
            if (replaced != null) {
                this.uniqueIds.remove(replaced.runtimeId());
            }

            this.uniqueIds.put(runtimeId, uniqueId);
            if (this.enabled) {
                this.draw(entity);
                this.drawer.flush();
            }
        });
    }

    private void resize(long runtimeId, EntityDataMap metadata) {
        if (metadata == null || !(metadata.containsKey(EntityDataTypes.WIDTH) || metadata.containsKey(EntityDataTypes.HEIGHT) || metadata.containsKey(EntityDataTypes.SCALE))) {
            return;
        }

        this.clientLoop.execute(() -> {
            Long uniqueId = this.uniqueIds.get(runtimeId);
            Entity entity = uniqueId == null ? null : this.entities.get(uniqueId);
            if (entity == null) {
                return;
            }

            Entity resized = new Entity(entity.uniqueId(), runtimeId, entity.name(), Size.of(metadata, entity.size()));
            this.entities.put(resized.uniqueId(), resized);
            if (this.enabled) {
                this.draw(resized);
                this.drawer.flush();
            }
        });
    }

    private void remove(long uniqueId) {
        Entity entity = this.entities.remove(uniqueId);
        if (entity == null) {
            return;
        }

        this.uniqueIds.remove(entity.runtimeId());
        this.erase(entity);
        this.drawer.flush();
    }

    private void enterDimension(int dimension) {
        for (Entity entity : this.entities.values()) {
            this.erase(entity);
        }

        this.drawer.flush();
        this.entities.clear();
        this.uniqueIds.clear();
        this.dimension = dimension;
    }

    private void draw(Entity entity) {
        Vector3f bounds = entity.size().bounds();
        DebugBox box = new DebugBox();
        this.attach(box, entity, Vector3f.from(0, bounds.getY() / 2, 0));
        box.setBoxBounds(bounds);
        box.setColor(BOX_COLOR);

        DebugText label = new DebugText();
        this.attach(label, entity, Vector3f.from(0, bounds.getY() + LABEL_GAP, 0));
        label.setText(entity.name() + "\n#" + entity.runtimeId());
        label.setColor(Color.WHITE);
        label.setBackgroundColor(LABEL_BACKGROUND);
        label.setDepthTest(true);

        this.drawer.draw(new Key(entity.uniqueId(), Part.BOX), box);
        this.drawer.draw(new Key(entity.uniqueId(), Part.LABEL), label);
    }

    private void attach(DebugShape shape, Entity entity, Vector3f offset) {
        shape.setDimension(this.dimension);
        shape.setPosition(offset);
        shape.setScale(1f);
        shape.setTotalTimeLeft(0f);
        shape.setMaximumRenderDistance(RENDER_DISTANCE);
        shape.setAttachedToEntityId(entity.uniqueId());
    }

    private void erase(Entity entity) {
        this.drawer.remove(new Key(entity.uniqueId(), Part.BOX));
        this.drawer.remove(new Key(entity.uniqueId(), Part.LABEL));
    }

    private static String typeName(String identifier) {
        int colon = identifier.indexOf(':');
        return colon < 0 ? identifier : identifier.substring(colon + 1);
    }

    private enum Part {
        BOX, LABEL
    }

    private record Key(long uniqueId, Part part) {
    }

    private record Entity(long uniqueId, long runtimeId, String name, Size size) {
    }

    private record Size(float width, float height, float scale) {

        private static final Size DEFAULT = new Size(1, 1, 1);

        private static Size of(EntityDataMap metadata, Size before) {
            if (metadata == null) {
                return before;
            }

            return new Size(
                    positive(metadata.get(EntityDataTypes.WIDTH), before.width()),
                    positive(metadata.get(EntityDataTypes.HEIGHT), before.height()),
                    positive(metadata.get(EntityDataTypes.SCALE), before.scale())
            );
        }

        private static float positive(Float value, float otherwise) {
            return value != null && value > 0 ? value : otherwise;
        }

        private Vector3f bounds() {
            return Vector3f.from(this.width * this.scale, this.height * this.scale, this.width * this.scale);
        }
    }
}
