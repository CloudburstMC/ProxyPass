package org.cloudburstmc.proxypass.network.bedrock.util;

import org.cloudburstmc.protocol.bedrock.data.auth.AuthType;
import org.cloudburstmc.protocol.bedrock.data.auth.TokenPayload;
import org.cloudburstmc.protocol.bedrock.util.ChainValidationResult;
import org.cloudburstmc.protocol.bedrock.util.ChainValidationResult.IdentityData;
import org.cloudburstmc.protocol.bedrock.util.EncryptionUtils;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwt.JwtClaims;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.security.KeyPair;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ForgeryUtilsTest {

    @Test
    void forgesASelfSignedTokenForCurrentVersions() throws Exception {
        KeyPair pair = EncryptionUtils.createKeyPair();

        TokenPayload payload = ForgeryUtils.forgeOfflineAuth(pair, steve());

        ChainValidationResult result = EncryptionUtils.validatePayload(payload);
        assertEquals(AuthType.SELF_SIGNED, payload.getAuthType());
        assertFalse(result.signed());
        assertEquals("Steve", result.identityClaims().extraData.displayName);
        assertEquals("123", result.identityClaims().extraData.xuid);
        assertEquals("mid-1", result.identityClaims().extraData.minecraftId);
        assertEquals(pair.getPublic(), result.identityClaims().parsedIdentityPublicKey());
    }

    @Test
    void issuesTheTokenNowRatherThanAtExpiry() throws Exception {
        KeyPair pair = EncryptionUtils.createKeyPair();

        TokenPayload token = ForgeryUtils.forgeOfflineAuth(pair, steve());

        JsonWebSignature jws = new JsonWebSignature();
        jws.setCompactSerialization(token.getToken());
        JwtClaims claims = JwtClaims.parse(jws.getUnverifiedPayload());
        long now = System.currentTimeMillis() / 1000;
        assertTrue(Math.abs(claims.getIssuedAt().getValue() - now) < 60);
        assertTrue(claims.getExpirationTime().getValue() > now + 3600);
    }

    @Test
    void signsSkinDataWithTheLoginKey() throws Exception {
        KeyPair pair = EncryptionUtils.createKeyPair();

        String jwt = ForgeryUtils.forgeSkinData(pair, Map.of("SkinId", "steve"));

        JsonWebSignature jws = new JsonWebSignature();
        jws.setCompactSerialization(jwt);
        jws.setKey(pair.getPublic());

        assertTrue(jws.verifySignature());
        assertTrue(jws.getPayload().contains("\"SkinId\":\"steve\""));
    }

    private static IdentityData steve() throws Exception {
        Constructor<IdentityData> constructor = IdentityData.class.getDeclaredConstructor(
                String.class, UUID.class, String.class, String.class, String.class);
        constructor.setAccessible(true);

        return constructor.newInstance("Steve", UUID.randomUUID(), "123", null, "mid-1");
    }
}
