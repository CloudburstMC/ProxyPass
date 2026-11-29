package org.cloudburstmc.proxypass.capture;

import java.time.Instant;

/**
 * Whose session a capture is and what it spoke.
 */
public record CaptureHeader(String player, String xuid, String minecraftVersion, int protocolVersion, Instant start) {
}
