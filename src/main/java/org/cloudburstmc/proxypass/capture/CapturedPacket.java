package org.cloudburstmc.proxypass.capture;

import javax.annotation.Nullable;
import java.time.Instant;

/**
 * A packet as it passed the proxy.
 *
 * @param bytes   The packet as it was on the wire, header included
 * @param json    The decoded packet as compact JSON, or null if it could not be written as JSON
 * @param blocked Whether the proxy dropped it instead of passing it on
 */
public record CapturedPacket(Instant time, Direction direction, int id, String name, byte[] bytes, @Nullable String json, boolean blocked) {

    public enum Direction {
        CLIENT_BOUND, SERVER_BOUND
    }
}
