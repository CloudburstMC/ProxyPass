package org.cloudburstmc.proxypass.auth;

/**
 * Who the proxy logs in to the backend as: the signed-in account, or the client in offline mode.
 */
public record AuthData(String displayName, String xuid) {
}
