package org.cloudburstmc.proxypass.auth;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class AccountIdentityTest {

    @Test
    void readsTheIdentityFromBase64UrlJwts() {
        String claims = "{\"xname\":\"Kaz~~~???\",\"xid\":\"2535412245590642\"}";
        assertTrue(Base64.getUrlEncoder().encodeToString(claims.getBytes(StandardCharsets.UTF_8)).matches(".*[-_].*"));

        AccountIdentity identity = AccountIdentity.of(account("Kaz~~~???", "2535412245590642"));

        assertEquals("Kaz~~~???", identity.displayName());
        assertEquals("2535412245590642", identity.xuid());
        assertEquals("Kaz~~~??? (2535412245590642)", identity.toString());
    }

    @Test
    void matchesByGamertagXuidOrListedName() {
        AccountIdentity identity = AccountIdentity.of(account("Steve", "123"));

        assertTrue(identity.matches("steve"));
        assertTrue(identity.matches("123"));
        assertTrue(identity.matches("Steve (123)"));
        assertFalse(identity.matches("Alex"));
    }

    @Test
    void knowsNobodyWithoutAnIdentity() {
        AccountIdentity identity = AccountIdentity.of(new JsonObject());

        assertNull(identity.displayName());
        assertNull(identity.xuid());
        assertFalse(identity.matches("Steve"));
        assertEquals("Unknown account", identity.toString());
    }

    private static JsonObject account(String gamertag, String xuid) {
        String claims = "{\"xname\":\"%s\",\"xid\":\"%s\"}".formatted(gamertag, xuid);
        byte[] bytes = claims.getBytes(StandardCharsets.UTF_8);
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

        JsonObject token = new JsonObject();
        token.addProperty("token", "e30." + encoded + ".c2ln");

        JsonObject account = new JsonObject();
        account.add("minecraftMultiplayerToken", token);

        return account;
    }
}
