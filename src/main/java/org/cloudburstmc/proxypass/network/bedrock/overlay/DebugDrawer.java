package org.cloudburstmc.proxypass.network.bedrock.overlay;

import org.cloudburstmc.protocol.bedrock.data.debugshape.DebugShape;
import org.cloudburstmc.protocol.bedrock.packet.DebugDrawerPacket;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Draws shapes in one player's game, each under a key. Nothing is sent until {@link #flush()}. Use on the client's
 * event loop only.
 */
public class DebugDrawer {

    private final Consumer<DebugDrawerPacket> send;
    private final Map<Object, Drawn> drawn = new HashMap<>();
    private final List<DebugShape> pending = new ArrayList<>();
    private long nextId = ThreadLocalRandom.current().nextLong(1L << 62, Long.MAX_VALUE - (1L << 40));

    public DebugDrawer(Consumer<DebugDrawerPacket> send) {
        this.send = send;
    }

    public void draw(Object key, DebugShape shape) {
        Drawn previous = this.drawn.get(key);
        long id = previous == null ? this.nextId++ : previous.id();
        if (previous != null && previous.dimension() != shape.getDimension()) {
            this.pending.add(new DebugShape(id, previous.dimension()));
        }

        shape.setId(id);
        this.drawn.put(key, new Drawn(id, shape.getDimension()));
        this.pending.add(shape);
    }

    public void remove(Object key) {
        Drawn removed = this.drawn.remove(key);
        if (removed != null) {
            this.pending.add(new DebugShape(removed.id(), removed.dimension()));
        }
    }

    public void removeIf(Predicate<Object> keys) {
        Iterator<Map.Entry<Object, Drawn>> entries = this.drawn.entrySet().iterator();
        while (entries.hasNext()) {
            Map.Entry<Object, Drawn> entry = entries.next();
            if (keys.test(entry.getKey())) {
                this.pending.add(new DebugShape(entry.getValue().id(), entry.getValue().dimension()));
                entries.remove();
            }
        }
    }

    public boolean isDrawn(Object key) {
        return this.drawn.containsKey(key);
    }

    public void flush() {
        if (this.pending.isEmpty()) {
            return;
        }

        DebugDrawerPacket packet = new DebugDrawerPacket();
        packet.getShapes().addAll(this.pending);
        this.pending.clear();
        this.send.accept(packet);
    }

    private record Drawn(long id, int dimension) {
    }
}
