package org.cloudburstmc.proxypass.network.bedrock.session;

import lombok.RequiredArgsConstructor;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.protocol.bedrock.data.debugshape.DebugBox;
import org.cloudburstmc.protocol.bedrock.data.debugshape.DebugShape;
import org.cloudburstmc.protocol.bedrock.data.definitions.DimensionDefinition;
import org.cloudburstmc.protocol.bedrock.packet.*;

import java.awt.*;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

/**
 * Tracks the local player's chunk using a serial executor for all updates.
 */
@RequiredArgsConstructor
public final class ChunkBorders {

    private static final int CHUNK_SIZE = 16;
    private static final Color CHUNK_COLOR = new Color(0xFFE45E);
    private static final Color SUBCHUNK_COLOR = new Color(0x55DDF5);

    private final Executor clientLoop;
    private final Consumer<DebugDrawerPacket> send;
    private final long chunkId = ThreadLocalRandom.current().nextLong(1L << 62, Long.MAX_VALUE - 1);
    private final long subchunkId = this.chunkId + 1;
    private final Map<Integer, Height> dimensionHeights = new HashMap<>();

    private boolean enabled;
    private boolean ready;
    private Long runtimeEntityId;
    private int dimension;
    private Vector3f position;
    private Outline drawn;

    public void setEnabled(boolean enabled) {
        this.clientLoop.execute(() -> {
            this.enabled = enabled;
            if (enabled) {
                this.update();
            } else {
                this.clear();
            }
        });
    }

    public void observeClientBound(BedrockPacket packet) {
        switch (packet) {
            case StartGamePacket start -> this.start(start.getRuntimeEntityId(), start.getDimensionId(), start.getPlayerPosition());
            case ChangeDimensionPacket change -> this.changeDimension(change.getDimension(), change.getPosition());
            case DimensionDataPacket data -> {
                List<DimensionDefinition> definitions = List.copyOf(data.getDefinitions());
                this.clientLoop.execute(() -> {
                    for (DimensionDefinition definition : definitions) {
                        this.applyHeight(
                                definition.getDimensionType(),
                                definition.getMinimumHeight(),
                                definition.getMaximumHeight()
                        );
                    }
                });
            }
            case MovePlayerPacket movement -> this.moveLocalPlayer(movement.getRuntimeEntityId(), movement.getPosition());
            default -> {
            }
        }
    }

    public void observeServerBound(BedrockPacket packet) {
        if (packet instanceof PlayerAuthInputPacket input) {
            this.playerInput(input.getPosition());
        } else if (packet instanceof SetLocalPlayerAsInitializedPacket) {
            this.playerReady();
        }
    }

    public void start(long runtimeEntityId, int dimension, Vector3f position) {
        this.clientLoop.execute(() -> {
            this.runtimeEntityId = runtimeEntityId;
            this.enterDimension(dimension, position);
        });
    }

    public void changeDimension(int dimension, Vector3f position) {
        this.clientLoop.execute(() -> this.enterDimension(dimension, position));
    }

    public void playerReady() {
        this.clientLoop.execute(() -> {
            this.ready = true;
            this.update();
        });
    }

    public void playerInput(Vector3f position) {
        this.clientLoop.execute(() -> {
            if (this.position != null) {
                this.ready = true;
                this.move(position);
            }
        });
    }

    public void defineHeight(int dimension, int minY, int maxY) {
        this.clientLoop.execute(() -> this.applyHeight(dimension, minY, maxY));
    }

    public void moveLocalPlayer(long runtimeEntityId, Vector3f position) {
        this.clientLoop.execute(() -> {
            if (this.runtimeEntityId != null && this.runtimeEntityId == runtimeEntityId) {
                this.move(position);
            }
        });
    }

    private void enterDimension(int dimension, Vector3f position) {
        this.clear();
        this.ready = false;
        this.dimension = dimension;
        this.position = null;
        this.move(position);
    }

    private void applyHeight(int dimension, int minY, int maxY) {
        if (minY < maxY) {
            this.dimensionHeights.put(dimension, new Height(minY, maxY));
            if (this.dimension == dimension) {
                this.update();
            }
        }
    }

    private void move(Vector3f position) {
        if (position == null || !Float.isFinite(position.getX()) || !Float.isFinite(position.getY()) || !Float.isFinite(position.getZ())) {
            return;
        }

        this.position = position;
        this.update();
    }

    private void update() {
        if (!this.enabled || !this.ready || this.position == null) {
            return;
        }

        Height height = this.dimensionHeights.get(this.dimension);
        if (height == null) {
            height = switch (this.dimension) {
                case 0 -> new Height(-64, 320);
                case 1 -> new Height(0, 128);
                case 2 -> new Height(0, 256);
                default -> null;
            };
        }

        if (height == null) {
            return;
        }

        int x = chunkOrigin(this.position.getFloorX());
        int z = chunkOrigin(this.position.getFloorZ());
        int y = Math.clamp(this.position.getFloorY(), height.min(), height.max() - 1);
        int subchunkY = chunkOrigin(y);
        Outline next = new Outline(this.dimension, x, z, subchunkY, height);
        if (next.equals(this.drawn)) {
            return;
        }

        DebugDrawerPacket packet = new DebugDrawerPacket();
        if (this.drawn == null || !next.sameColumn(this.drawn)) {
            packet.getShapes().add(this.box(this.chunkId, x, z, height.min(), height.max(), CHUNK_SIZE, CHUNK_COLOR));
        }

        int bottom = Math.max(subchunkY, height.min());
        int top = Math.min(subchunkY + CHUNK_SIZE, height.max());
        packet.getShapes().add(this.box(this.subchunkId, x, z, bottom, top, CHUNK_SIZE - 0.01f, SUBCHUNK_COLOR));
        this.send.accept(packet);
        this.drawn = next;
    }

    private DebugBox box(long id, int x, int z, int minY, int maxY, float width, Color color) {
        DebugBox box = new DebugBox();
        box.setId(id);
        box.setDimension(this.dimension);
        box.setPosition(Vector3f.from(x + 8f, (minY + maxY) / 2f, z + 8f));
        box.setBoxBounds(Vector3f.from(width, maxY - minY, width));
        box.setScale(1f);
        box.setTotalTimeLeft(0f);
        box.setColor(color);
        return box;
    }

    private void clear() {
        if (this.drawn == null) {
            return;
        }

        DebugDrawerPacket packet = new DebugDrawerPacket();
        packet.getShapes().add(new DebugShape(this.chunkId, this.drawn.dimension()));
        packet.getShapes().add(new DebugShape(this.subchunkId, this.drawn.dimension()));
        this.send.accept(packet);
        this.drawn = null;
    }

    private static int chunkOrigin(int block) {
        return Math.floorDiv(block, CHUNK_SIZE) * CHUNK_SIZE;
    }

    private record Height(int min, int max) {
    }

    private record Outline(int dimension, int x, int z, int subchunkY, Height height) {
        private boolean sameColumn(Outline other) {
            return this.dimension == other.dimension && this.x == other.x && this.z == other.z && this.height.equals(other.height);
        }
    }
}
