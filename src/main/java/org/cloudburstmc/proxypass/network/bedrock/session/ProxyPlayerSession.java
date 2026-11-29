package org.cloudburstmc.proxypass.network.bedrock.session;

import io.netty.buffer.ByteBuf;
import io.netty.util.ReferenceCountUtil;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.log4j.Log4j2;
import org.cloudburstmc.protocol.bedrock.BedrockSession;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.util.ChainValidationResult;
import org.cloudburstmc.proxypass.ProxyPass;
import org.cloudburstmc.proxypass.auth.AuthData;
import org.cloudburstmc.proxypass.capture.CaptureHeader;
import org.cloudburstmc.proxypass.capture.CapturedPacket;
import org.cloudburstmc.proxypass.network.bedrock.logging.SessionLogger;
import tools.jackson.core.JacksonException;

import javax.annotation.Nullable;
import java.security.KeyPair;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

@Log4j2
@Getter
public class ProxyPlayerSession {

    private final ProxyServerSession upstream;
    private final ProxyClientSession downstream;
    private final ProxyPass proxy;
    private final ChainValidationResult.IdentityData identityData;
    private final AuthData authData;
    private final CaptureHeader header;
    private final SessionLogger logger;
    @Nullable
    private final String joinAddress;

    @Getter(AccessLevel.PACKAGE)
    private final KeyPair proxyKeyPair;

    @Getter(AccessLevel.NONE)
    private final AtomicBoolean closed = new AtomicBoolean();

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
        this.proxy = proxy;
        this.authData = authData;
        this.identityData = identityData;
        this.proxyKeyPair = proxyKeyPair;
        this.joinAddress = joinAddress;
        this.header = new CaptureHeader(authData.displayName(), authData.xuid(), ProxyPass.CODEC.getMinecraftVersion(), ProxyPass.CODEC.getProtocolVersion(), Instant.now());
        this.logger = new SessionLogger(proxy.getConfiguration(), proxy.getSessionsDir(), this.header);
        this.logger.start();
        proxy.getSessionInitHandler().accept(this);
    }

    public void capture(BedrockPacketWrapper wrapper, CapturedPacket.Direction direction, boolean blocked) {
        BedrockPacket packet = wrapper.getPacket();
        Consumer<CapturedPacket> listener = this.captureListener;
        boolean unwatched = listener == null && !this.logger.isLoggingPackets();
        if (unwatched || this.proxy.isHiddenPacket(packet.getClass())) {
            return;
        }

        ByteBuf buffer = wrapper.getPacketBuffer();
        byte[] bytes = new byte[buffer.readableBytes()];
        buffer.getBytes(buffer.readerIndex(), bytes);
        Instant time = Instant.now();
        int id = wrapper.getPacketId();

        ReferenceCountUtil.retain(packet);
        this.proxy.getCaptureExecutor().execute(() -> {
            try {
                String name = packet.getClass().getSimpleName();
                CapturedPacket captured = new CapturedPacket(time, direction, id, name, bytes, json(packet), blocked);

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
        target.getPeer().getChannel().eventLoop().execute(() -> {
            if (target.isConnected() && target.getPeer().getChannel().isActive()) {
                target.disconnect(disconnectReason, hideReason);
            }
        });
        source.getPeer().getChannel().close();

        this.proxy.getCaptureExecutor().execute(() -> {
            this.logger.close();
            this.onClose.run();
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
