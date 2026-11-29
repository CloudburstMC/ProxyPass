package org.cloudburstmc.proxypass.capture;

import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;

import javax.annotation.Nullable;
import java.time.Instant;

/**
 * A packet received by the proxy or encoded for sending.
 *
 * @param bytes       The received or encoded bytes, including the packet header
 * @param json        The packet fields as compact JSON, or null when unavailable
 * @param blocked     Whether a packet filter blocked the received packet
 * @param observation Where the proxy saw the packet and which reception it belongs to, or null in older captures
 */
public record CapturedPacket(Instant time, Direction direction, int id, String name, byte[] bytes, @Nullable String json, boolean blocked, @Nullable Observation observation) {

    public CapturedPacket(Instant time, Direction direction, int id, String name, byte[] bytes, @Nullable String json, boolean blocked) {
        this(time, direction, id, name, bytes, json, blocked, null);
    }

    public record Observation(
            Stage stage,
            long correlation,
            int sender,
            int target,
            @Nullable PacketRecipient recipient,
            boolean rawForward
    ) {
    }

    public enum Stage {
        RECEIVED, ENCODED
    }

    public enum Direction {
        CLIENT_BOUND, SERVER_BOUND
    }
}
