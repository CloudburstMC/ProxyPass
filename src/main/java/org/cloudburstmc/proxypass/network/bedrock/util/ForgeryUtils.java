package org.cloudburstmc.proxypass.network.bedrock.util;

import lombok.experimental.UtilityClass;
import net.raphimc.minecraftauth.bedrock.BedrockAuthManager;
import org.cloudburstmc.protocol.bedrock.data.auth.AuthType;
import org.cloudburstmc.protocol.bedrock.data.auth.TokenPayload;
import org.cloudburstmc.protocol.bedrock.util.ChainValidationResult.IdentityData;
import org.jose4j.json.internal.json_simple.JSONObject;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.NumericDate;
import org.jose4j.jwx.HeaderParameterNames;
import org.jose4j.lang.JoseException;

import java.net.InetSocketAddress;
import java.security.KeyPair;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Logins the proxy sends the backend in the player's place.
 */
@UtilityClass
public class ForgeryUtils {

    private static final int FIRST_CHAINLESS_PROTOCOL = 944;

    public static TokenPayload forgeOfflineAuth(KeyPair pair, IdentityData identity) {
        String publicKey = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        long now = System.currentTimeMillis();

        JwtClaims claims = new JwtClaims();
        claims.setNotBefore(NumericDate.fromMilliseconds(now - TimeUnit.SECONDS.toMillis(1)));
        claims.setExpirationTime(NumericDate.fromMilliseconds(now + TimeUnit.DAYS.toMillis(1)));
        claims.setIssuedAt(NumericDate.fromMilliseconds(now));
        claims.setClaim("cpk", publicKey);
        claims.setClaim("xname", identity.displayName);
        claims.setClaim("xid", identity.xuid);
        if (identity.minecraftId != null) {
            claims.setClaim("mid", identity.minecraftId);
        }

        return new TokenPayload(sign(pair, publicKey, claims.toJson()), AuthType.SELF_SIGNED);
    }

    public static TokenPayload forgeOnlineAuth(BedrockAuthManager authManager) {
        return new TokenPayload(authManager.getMinecraftMultiplayerToken().getCached().getToken(), AuthType.FULL);
    }

    public static String forgeSkinData(KeyPair pair, Map<String, ?> skinData) {
        String publicKey = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        return sign(pair, publicKey, JSONObject.toJSONString(skinData));
    }

    public static String forgeOnlineSkinData(BedrockAuthManager authManager, Map<String, ?> skinData, InetSocketAddress serverAddress, int protocolVersion) {
        Map<String, Object> data = new HashMap<>(skinData);
        data.put("DeviceId", authManager.getDeviceId().toString().replace("-", ""));
        if (protocolVersion < FIRST_CHAINLESS_PROTOCOL) {
            data.put("DeviceOS", 1);
        }

        data.put("ThirdPartyName", authManager.getMinecraftMultiplayerToken().getCached().getDisplayName());
        data.put("ServerAddress", serverAddress.getHostString() + ":" + serverAddress.getPort());
        return forgeSkinData(authManager.getSessionKeyPair(), data);
    }

    private static String sign(KeyPair pair, String publicKey, String payload) {
        JsonWebSignature jws = new JsonWebSignature();
        jws.setAlgorithmHeaderValue("ES384");
        jws.setHeader(HeaderParameterNames.X509_URL, publicKey);
        jws.setPayload(payload);
        jws.setKey(pair.getPrivate());

        try {
            return jws.getCompactSerialization();
        } catch (JoseException e) {
            throw new IllegalStateException("Unable to sign the login", e);
        }
    }
}
