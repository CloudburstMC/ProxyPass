package org.cloudburstmc.proxypass.network.bedrock.session;

import io.netty.buffer.ByteBuf;
import io.netty.channel.EventLoop;
import io.netty.util.AttributeKey;
import io.netty.util.ReferenceCountUtil;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.log4j.Log4j2;
import org.cloudburstmc.protocol.bedrock.BedrockSession;
import org.cloudburstmc.protocol.bedrock.codec.BedrockPacketDefinition;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import org.cloudburstmc.protocol.bedrock.packet.UnknownPacket;
import org.cloudburstmc.protocol.bedrock.util.ChainValidationResult;
import org.cloudburstmc.protocol.bedrock.util.PacketFlag;
import org.cloudburstmc.proxypass.Configuration;
import org.cloudburstmc.proxypass.ProxyPass;
import org.cloudburstmc.proxypass.auth.AuthData;
import org.cloudburstmc.proxypass.capture.CaptureHeader;
import org.cloudburstmc.proxypass.capture.CapturedPacket;
import org.cloudburstmc.proxypass.network.bedrock.ProxyBedrockPeer;
import org.cloudburstmc.proxypass.network.bedrock.ProxyBedrockPeer.Reception;
import org.cloudburstmc.proxypass.network.bedrock.logging.SessionLogger;
import org.cloudburstmc.proxypass.network.bedrock.overlay.ChunkBorders;
import org.cloudburstmc.proxypass.network.bedrock.overlay.DebugDrawer;
import org.cloudburstmc.proxypass.network.bedrock.overlay.EntityBoxes;
import tools.jackson.core.JacksonException;

import javax.annotation.Nullable;
import java.security.KeyPair;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

@Log4j2
@Getter
public class ProxyPlayerSession {

    public static final AttributeKey<ProxyPlayerSession> CAPTURE_SESSION = AttributeKey.valueOf("proxypass-capture-session");

    private final ProxyServerSession upstream;
    private final ProxyClientSession downstream;
    private final ProxyPass proxy;
    private final ChainValidationResult.IdentityData identityData;
    private final AuthData authData;
    private final CaptureHeader header;
    private final SessionLogger logger;
    private final ChunkBorders chunkBorders;
    private final EntityBoxes entityBoxes;
    @Nullable
    private final String joinAddress;

    @Getter(AccessLevel.PACKAGE)
    private final KeyPair proxyKeyPair;

    @Getter(AccessLevel.NONE)
    private final AtomicBoolean closed = new AtomicBoolean();
    @Getter(AccessLevel.NONE)
    private final AtomicLong nextReception = new AtomicLong();

    @Setter
    @Nullable
    private volatile Consumer<CapturedPacket> captureListener;

    @Setter
    private volatile Runnable onClose = () -> {};

    public ProxyPlayerSession(ProxyServerSession upstream, ProxyClientSession downstream, ProxyPass proxy,
                              AuthData authData, ChainValidationResult.IdentityData identityData,
                              KeyPair proxyKeyPair, @Nullable String joinAddress) {
        this.upstream = upstream;
        this.downstream = downstream;
        DebugDrawer drawer = new DebugDrawer(packet -> ProxyBedrockPeer.duringReception(null, () -> this.upstream.sendPacket(packet)));
        this.chunkBorders = new ChunkBorders(this::onClientLoop, drawer);
        this.entityBoxes = new EntityBoxes(this::onClientLoop, drawer);
        this.proxy = proxy;
        this.authData = authData;
        this.identityData = identityData;
        this.proxyKeyPair = proxyKeyPair;
        this.joinAddress = joinAddress;
        this.header = new CaptureHeader(
                authData.displayName(), authData.xuid(),
                ProxyPass.CODEC.getMinecraftVersion(), ProxyPass.CODEC.getProtocolVersion(),
                Instant.now()
        );
        this.logger = new SessionLogger(proxy.getConfiguration(), proxy.getSessionsDir(), this.header);
        this.logger.start();
        proxy.getSessionInitHandler().accept(this);
        upstream.getPeer().getChannel().attr(CAPTURE_SESSION).set(this);
        downstream.getPeer().getChannel().attr(CAPTURE_SESSION).set(this);
        this.refreshOverlays();
    }

    public void refreshOverlays() {
        Configuration.PacketSettings packets = this.proxy.getConfiguration().getPackets();
        this.onClientLoop(() -> {
            this.chunkBorders.setEnabled(packets.isChunkBorders());
            this.entityBoxes.setEnabled(packets.isEntityBoxes());
        });
    }

    public Reception captureReceived(BedrockPacketWrapper wrapper, CapturedPacket.Direction direction, boolean blocked) {
        Reception reception = new Reception(this.nextReception.incrementAndGet(), wrapper.getPacket().getClass());
        this.capture(wrapper, direction, blocked, CapturedPacket.Stage.RECEIVED, reception);
        return reception;
    }

    public void captureEncoded(BedrockPacketWrapper wrapper, CapturedPacket.Direction direction) {
        Reception reception = null;
        Set<PacketFlag> flags = wrapper.getFlagsRaw();
        if (flags != null) {
            for (PacketFlag flag : flags) {
                if (flag instanceof Reception source) {
                    reception = source;
                    break;
                }
            }
        }

        if (reception == null) {
            reception = ProxyBedrockPeer.currentReception();
        }

        this.capture(wrapper, direction, false, CapturedPacket.Stage.ENCODED, reception);
    }

    @SuppressWarnings("resource") // The channel's event loop is shared, not ours to close
    public void disconnect(BedrockSession source, CharSequence reason, boolean hideReason) {
        if (source != this.upstream && source != this.downstream) {
            throw new IllegalArgumentException("Session does not belong to this player");
        }

        if (!this.closed.compareAndSet(false, true)) {
            return;
        }

        BedrockSession target = source == this.upstream ? this.downstream : this.upstream;
        String disconnectReason = reason == null ? null : reason.toString();
        Reception reception = ProxyBedrockPeer.currentReception();
        target.getPeer().getChannel().eventLoop().execute(() -> {
            try {
                if (target.isConnected() && target.getPeer().getChannel().isActive()) {
                    ProxyBedrockPeer.duringReception(reception, () -> target.disconnect(disconnectReason, hideReason));
                }
            } finally {
                this.proxy.getCaptureExecutor().execute(() -> {
                    this.logger.close();
                    this.onClose.run();
                });
            }
        });
        source.getPeer().getChannel().close();
    }

    @SuppressWarnings("resource") // The channel's event loop is shared, not ours to close
    private void onClientLoop(Runnable action) {
        EventLoop loop = this.upstream.getPeer().getChannel().eventLoop();
        if (loop.inEventLoop()) {
            if (!this.closed.get()) {
                action.run();
            }
            return;
        }

        loop.execute(() -> {
            if (!this.closed.get()) {
                action.run();
            }
        });
    }

    private void capture(BedrockPacketWrapper wrapper, CapturedPacket.Direction direction, boolean blocked, CapturedPacket.Stage stage, @Nullable Reception reception) {
        BedrockPacket packet = wrapper.getPacket();
        Class<? extends BedrockPacket> type = packet instanceof UnknownPacket && reception != null ? reception.packetType() : packet.getClass();
        if (type == LoginPacket.class) {
            return;
        }

        Consumer<CapturedPacket> listener = this.captureListener;
        boolean unwatched = listener == null && !this.logger.isLoggingPackets();
        if (unwatched || this.proxy.isHiddenPacket(type)) {
            return;
        }

        String name = type.getSimpleName();
        ByteBuf buffer = wrapper.getPacketBuffer();
        byte[] bytes = new byte[buffer.readableBytes()];
        buffer.getBytes(buffer.readerIndex(), bytes);
        Instant time = Instant.now();
        int id = wrapper.getPacketId();

        boolean clientBound = direction == CapturedPacket.Direction.CLIENT_BOUND;
        boolean encoded = stage == CapturedPacket.Stage.ENCODED;
        boolean rawForward = encoded && packet instanceof UnknownPacket;
        boolean upstreamLeg = clientBound == encoded;
        BedrockSession session = upstreamLeg ? this.upstream : this.downstream;
        BedrockPacketDefinition<? extends BedrockPacket> definition = session.getCodec().getPacketDefinition(id);
        CapturedPacket.Observation observation = new CapturedPacket.Observation(
                stage,
                reception == null ? 0 : reception.id(),
                wrapper.getSenderSubClientId(),
                wrapper.getTargetSubClientId(),
                definition == null ? null : definition.getRecipient(),
                rawForward
        );

        ReferenceCountUtil.retain(packet);
        this.proxy.getCaptureExecutor().execute(() -> {
            try {
                String fields = rawForward ? null : json(packet);
                CapturedPacket captured = new CapturedPacket(time, direction, id, name, bytes, fields, blocked, observation);

                this.logger.log(captured, packet);
                if (listener != null) {
                    listener.accept(captured);
                }
            } catch (RuntimeException e) {
                log.error("Unable to capture a {}", packet.getClass().getSimpleName(), e);
            } finally {
                ReferenceCountUtil.release(packet);
            }
        });
    }

    @Nullable
    private static String json(BedrockPacket packet) {
        try {
            return ProxyPass.JSON_MAPPER.writeValueAsString(packet);
        } catch (JacksonException e) {
            log.warn("Unable to write {} as JSON: {}", packet.getClass().getSimpleName(), e.getMessage());
            return null;
        }
    }
}
