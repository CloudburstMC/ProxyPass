package org.cloudburstmc.proxypass.network.bedrock.session;

import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import net.raphimc.minecraftauth.bedrock.BedrockAuthManager;
import net.raphimc.minecraftauth.bedrock.model.MinecraftMultiplayerToken;
import org.cloudburstmc.netty.util.nethernet.TransportIdentityBinding;
import org.cloudburstmc.protocol.bedrock.codec.BedrockPacketDefinition;
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.packet.*;
import org.cloudburstmc.protocol.bedrock.util.ChainValidationResult;
import org.cloudburstmc.protocol.bedrock.util.EncryptionUtils;
import org.cloudburstmc.protocol.common.DefinitionRegistry;
import org.cloudburstmc.protocol.common.PacketSignal;
import org.cloudburstmc.proxypass.Configuration;
import org.cloudburstmc.proxypass.ProxyPass;
import org.cloudburstmc.proxypass.auth.Account;
import org.cloudburstmc.proxypass.auth.AuthData;
import org.cloudburstmc.proxypass.network.Transport;
import org.cloudburstmc.proxypass.network.bedrock.util.ForgeryUtils;
import org.cloudburstmc.proxypass.network.bedrock.util.ItemDefinitionRegistries;
import org.cloudburstmc.proxypass.network.bedrock.util.SkinUtils;
import org.jose4j.json.JsonUtil;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.lang.JoseException;

import javax.crypto.SecretKey;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.KeyPair;
import java.security.PublicKey;
import java.security.interfaces.ECPublicKey;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

@Log4j2
@RequiredArgsConstructor
public class UpstreamPacketHandler implements BedrockPacketHandler {

    private final ProxyServerSession session;
    private final ProxyPass proxy;
    private final Account account;

    private Map<String, Object> skinData;
    private ChainValidationResult chain;
    private ProxyPlayerSession player;
    private Configuration.Address destination;
    private AuthData authData;
    private boolean networkConfigured;
    private boolean loginStarted;
    private boolean awaitingHandshake;

    @Override
    public PacketSignal handle(RequestNetworkSettingsPacket packet) {
        if (this.networkConfigured || this.loginStarted) {
            this.session.disconnect("Unexpected network settings request");
            return PacketSignal.HANDLED;
        }

        int protocolVersion = packet.getProtocolVersion();
        if (protocolVersion != ProxyPass.CODEC.getProtocolVersion()) {
            PlayStatusPacket status = new PlayStatusPacket();
            if (protocolVersion > ProxyPass.CODEC.getProtocolVersion()) {
                status.setStatus(PlayStatusPacket.Status.LOGIN_FAILED_SERVER_OLD);
            } else {
                status.setStatus(PlayStatusPacket.Status.LOGIN_FAILED_CLIENT_OLD);
            }

            session.sendPacketImmediately(status);
            return PacketSignal.HANDLED;
        }

        session.setCodec(ProxyPass.CODEC);
        this.networkConfigured = true;

        NetworkSettingsPacket networkSettingsPacket = new NetworkSettingsPacket();
        networkSettingsPacket.setCompressionThreshold(0);
        networkSettingsPacket.setCompressionAlgorithm(PacketCompressionAlgorithm.ZLIB);

        session.sendPacketImmediately(networkSettingsPacket);
        session.setCompression(PacketCompressionAlgorithm.ZLIB);
        return PacketSignal.HANDLED;
    }

    @Override
    public PacketSignal handle(LoginPacket packet) {
        if (!this.networkConfigured || this.loginStarted) {
            this.session.disconnect("Unexpected login packet");
            return PacketSignal.HANDLED;
        }

        this.loginStarted = true;

        try {
            ChainValidationResult chain = EncryptionUtils.validatePayload(packet.getAuthPayload());
            this.chain = chain;
            ECPublicKey identityPublicKey = (ECPublicKey) chain.identityClaims().parsedIdentityPublicKey();
            String clientJwt = packet.getClientJwt();

            if (!verifyJwt(clientJwt, identityPublicKey)) {
                throw new JoseException("Client data signature is invalid");
            }

            String mismatch = TransportIdentityBinding.mismatch(this.session.getPeer().getChannel(), identityPublicKey);
            if (mismatch != null) {
                throw new JoseException("Login identity does not match the transport identity");
            }

            Configuration configuration = this.proxy.getConfiguration();
            boolean verifyClients = configuration.getTransport() == Transport.NETHERNET && configuration.getNethernet().isVerifyClientAuthentication();
            if (verifyClients && !chain.signed()) {
                throw new JoseException("An authenticated client login is required");
            }

            JsonWebSignature jws = new JsonWebSignature();
            jws.setCompactSerialization(clientJwt);
            this.skinData = JsonUtil.parseJson(jws.getUnverifiedPayload());
            this.destination = this.proxy.destinationFor(chain.identityClaims().extraData);

            if (this.account == null) {
                ChainValidationResult.IdentityData identity = chain.identityClaims().extraData;
                this.authData = new AuthData(identity.displayName, identity.xuid);
            } else {
                MinecraftMultiplayerToken token = this.account.authManager().getMinecraftMultiplayerToken().getCached();
                this.authData = new AuthData(token.getDisplayName(), token.getXuid());
            }

            if (!configuration.getTransport().supportsPacketEncryption()) {
                this.initializeProxySession();
            } else {
                KeyPair handshakeKey = EncryptionUtils.createKeyPair();
                byte[] salt = EncryptionUtils.generateRandomToken();
                SecretKey secret = EncryptionUtils.getSecretKey(handshakeKey.getPrivate(), identityPublicKey, salt);

                ServerToClientHandshakePacket handshake = new ServerToClientHandshakePacket();
                handshake.setJwt(EncryptionUtils.createHandshakeJwt(handshakeKey, salt));
                this.awaitingHandshake = true;
                this.session.sendPacketImmediately(handshake);
                this.session.enableEncryption(secret);
            }
        } catch (Exception e) {
            session.disconnect("disconnectionScreen.internalError.cantConnect");
            throw new RuntimeException("Unable to complete login", e);
        }

        return PacketSignal.HANDLED;
    }

    @Override
    public PacketSignal handle(ClientToServerHandshakePacket packet) {
        if (!this.awaitingHandshake) {
            this.session.disconnect("Unexpected encryption handshake");
            return PacketSignal.HANDLED;
        }

        this.awaitingHandshake = false;
        this.initializeProxySession();
        return PacketSignal.HANDLED;
    }

    @Override
    public PacketSignal handle(PacketViolationWarningPacket packet) {
        int id = packet.getPacketCauseId();
        BedrockPacketDefinition<? extends BedrockPacket> definition = ProxyPass.CODEC.getPacketDefinition(id);
        String cause = definition == null ? "packet ID " + id : definition.getFactory().get().getClass().getSimpleName() + " (ID " + id + ")";
        String player = this.authData == null ? "The client" : this.authData.displayName();
        log.warn("{} could not read {}: {}, {}. {}", player, cause, packet.getType(), packet.getSeverity(), packet.getContext());
        return PacketSignal.UNHANDLED;
    }

    @Override
    public PacketSignal handle(ClientCacheStatusPacket packet) {
        if (this.proxy.getConfiguration().getPackets().isClientCache() || this.session.getSendSession() == null) {
            return PacketSignal.UNHANDLED;
        }

        ClientCacheStatusPacket off = new ClientCacheStatusPacket();
        off.setSupported(false);
        this.session.getSendSession().sendPacket(off);
        return PacketSignal.HANDLED;
    }

    @Override
    public void onDisconnect(CharSequence reason) {
        if (this.player != null) {
            this.player.disconnect(this.session, reason, false);
        }
    }

    @SuppressWarnings("resource") // The channel's event loop is shared, not ours to close
    private void initializeProxySession() {
        log.info("Initializing proxy session for {}", this.session.getSocketAddress());

        CompletableFuture<Void> tokens = this.account == null ? CompletableFuture.completedFuture(null)
                : CompletableFuture.runAsync(() -> {
                    try {
                        this.account.refreshIfExpired();
                    } catch (IOException e) {
                        throw new UncheckedIOException("Unable to refresh the account's tokens", e);
                    }
                });

        tokens.thenCompose(ignored -> this.connectBackend()).whenComplete((downstream, failure) -> {
            if (failure != null) {
                log.warn("Unable to connect to backend {}", this.destination.getAddress(), failure);
                this.session.getPeer().getChannel().eventLoop().execute(() -> {
                    if (this.session.isConnected()) {
                        this.session.disconnect("Unable to connect to the backend");
                    }
                });
            }
        });
    }

    private CompletableFuture<ProxyClientSession> connectBackend() {
        KeyPair keyPair;
        String identityToken;
        if (this.account == null) {
            keyPair = EncryptionUtils.createKeyPair();
            identityToken = null;
        } else {
            keyPair = this.account.authManager().getSessionKeyPair();
            identityToken = this.account.authManager().getMinecraftMultiplayerToken().getCached().getToken();
        }

        ChainValidationResult.IdentityData identity = this.chain.identityClaims().extraData;
        return this.proxy.newClient(this.destination, keyPair, identity, identityToken, downstream -> {
            if (!this.session.isConnected()) {
                downstream.getPeer().getChannel().close();
                return;
            }

            downstream.setCodec(ProxyPass.CODEC);
            downstream.setSendSession(this.session);
            this.session.setSendSession(downstream);
            this.seedDefinitionRegistries(downstream);

            Object joinAddress = this.skinData.get("ServerAddress");
            ProxyPlayerSession proxySession = new ProxyPlayerSession(this.session, downstream, this.proxy,
                    this.authData, identity, keyPair, joinAddress instanceof String address ? address : null);
            this.player = proxySession;
            downstream.setPlayer(proxySession);
            this.session.setPlayer(proxySession);

            this.saveLoginData(proxySession);

            LoginPacket login;
            try {
                login = this.prepareLoginPacket(proxySession);
            } catch (RuntimeException e) {
                log.error("Unable to prepare the backend login for {}", this.authData.displayName(), e);
                proxySession.disconnect(downstream, "Unable to log in to the backend", false);
                return;
            }

            downstream.setPacketHandler(new DownstreamLoginPacketHandler(downstream, proxySession, this.proxy, login));
            downstream.setLogging(true);

            RequestNetworkSettingsPacket packet = new RequestNetworkSettingsPacket();
            packet.setProtocolVersion(ProxyPass.CODEC.getProtocolVersion());
            downstream.sendPacketImmediately(packet);
        });
    }

    private void seedDefinitionRegistries(ProxyClientSession downstream) {
        DefinitionRegistry<ItemDefinition> itemDefinitions = ItemDefinitionRegistries.empty();
        downstream.getPeer().getCodecHelper().setBlockDefinitions(this.proxy.getBlockDefinitions());
        downstream.getPeer().getCodecHelper().setItemDefinitions(itemDefinitions);
        this.session.getPeer().getCodecHelper().setBlockDefinitions(this.proxy.getBlockDefinitions());
        this.session.getPeer().getCodecHelper().setItemDefinitions(itemDefinitions);
    }

    private void saveLoginData(ProxyPlayerSession proxySession) {
        try {
            proxySession.getLogger().saveJson("chainData", this.chain.rawIdentityClaims());
            proxySession.getLogger().saveJson("skinData", this.skinData);
            SkinUtils.saveSkin(proxySession, this.skinData);
        } catch (Exception e) {
            log.error("Unable to save the login data of {}", this.authData.displayName(), e);
        }
    }

    private LoginPacket prepareLoginPacket(ProxyPlayerSession proxySession) {
        int protocolVersion = ProxyPass.CODEC.getProtocolVersion();
        LoginPacket login = new LoginPacket();
        login.setProtocolVersion(protocolVersion);

        if (this.account == null) {
            KeyPair key = proxySession.getProxyKeyPair();
            ChainValidationResult.IdentityData identity = this.chain.identityClaims().extraData;
            login.setAuthPayload(ForgeryUtils.forgeOfflineAuth(key, identity));
            login.setClientJwt(ForgeryUtils.forgeSkinData(key, this.skinData));
        } else {
            BedrockAuthManager auth = this.account.authManager();
            login.setAuthPayload(ForgeryUtils.forgeOnlineAuth(auth));
            login.setClientJwt(ForgeryUtils.forgeOnlineSkinData(auth, this.skinData, this.destination.getAddress(), protocolVersion));
        }

        return login;
    }

    private static boolean verifyJwt(String jwt, PublicKey key) throws JoseException {
        JsonWebSignature jws = new JsonWebSignature();
        jws.setKey(key);
        jws.setCompactSerialization(jwt);
        return jws.verifySignature();
    }
}
