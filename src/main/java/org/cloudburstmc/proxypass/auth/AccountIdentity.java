package org.cloudburstmc.proxypass.auth;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Who a saved account is, read from its JSON without contacting Xbox Live.
 *
 * @param displayName The gamertag, or null if the account JSON has no identity
 * @param xuid        The XUID, or null if the account JSON has no identity
 */
public record AccountIdentity(@Nullable String displayName, @Nullable String xuid) {

    public static AccountIdentity of(JsonObject account) {
        try {
            String jwt = account.getAsJsonObject("minecraftMultiplayerToken").get("token").getAsString();
            String payload = new String(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]), StandardCharsets.UTF_8);
            JsonObject claims = JsonParser.parseString(payload).getAsJsonObject();
            return new AccountIdentity(string(claims, "xname"), string(claims, "xid"));
        } catch (RuntimeException e) {
            return new AccountIdentity(null, null);
        }
    }

    public boolean matches(String name) {
        return name.equalsIgnoreCase(this.displayName)
                || name.equals(this.xuid)
                || name.equalsIgnoreCase(this.toString());
    }

    @Nonnull
    @Override
    public String toString() {
        return this.displayName == null ? "Unknown account" : "%s (%s)".formatted(this.displayName, this.xuid);
    }

    @Nullable
    private static String string(JsonObject object, String key) {
        JsonElement element = object.get(key);
        return element == null || element.isJsonNull() ? null : element.getAsString();
    }
}
