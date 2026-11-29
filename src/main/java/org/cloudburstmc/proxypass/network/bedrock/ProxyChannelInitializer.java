package org.cloudburstmc.proxypass.network.bedrock;

import io.netty.channel.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.cloudburstmc.protocol.bedrock.BedrockPeer;
import org.cloudburstmc.protocol.bedrock.BedrockSession;
import org.cloudburstmc.protocol.bedrock.PacketDirection;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.CompressionCodec;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.CompressionStrategy;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.NoopCompression;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.SimpleCompressionStrategy;
import org.cloudburstmc.protocol.bedrock.netty.codec.packet.BedrockPacketCodec;
import org.cloudburstmc.protocol.bedrock.netty.codec.packet.BedrockPacketCodec_v3;
import org.cloudburstmc.protocol.bedrock.netty.initializer.BedrockChannelInitializer;
import org.cloudburstmc.proxypass.ProxyPass;
import org.cloudburstmc.proxypass.capture.CapturedPacket.Direction;
import org.cloudburstmc.proxypass.network.Transport;
import org.cloudburstmc.proxypass.network.bedrock.nethernet.NetherNetFrameCodec;
import org.cloudburstmc.proxypass.network.bedrock.session.ProxyPlayerSession;

import java.util.function.BiFunction;
import java.util.function.Consumer;

@Log4j2
@RequiredArgsConstructor
public class ProxyChannelInitializer<T extends BedrockSession> extends BedrockChannelInitializer<T> {

    private static final NetherNetFrameCodec FRAME_CODEC = new NetherNetFrameCodec();

    private final ProxyPass proxy;
    private final Transport transport;
    private final boolean incoming;
    private final BiFunction<BedrockPeer, Integer, T> factory;
    private final Consumer<T> initializer;

    @Override
    protected void preInitChannel(Channel channel) throws Exception {
        if (!this.proxy.registerConnection(channel, this.incoming)) {
            channel.close();
            throw new IllegalStateException("Proxy connection limit reached");
        }

        PacketDirection direction = this.incoming ? PacketDirection.CLIENT_BOUND : PacketDirection.SERVER_BOUND;
        channel.attr(PacketDirection.ATTRIBUTE).set(direction);

        if (this.transport == Transport.RAKNET) {
            super.preInitChannel(channel);
        } else {
            CompressionStrategy noCompression = new SimpleCompressionStrategy(new NoopCompression());
            channel.pipeline()
                    .addLast(NetherNetFrameCodec.NAME, FRAME_CODEC)
                    .addLast(CompressionCodec.NAME, new CompressionCodec(noCompression, false));
        }
    }

    @Override
    protected void initPacketCodec(Channel channel) throws Exception {
        if (this.transport == Transport.RAKNET) {
            super.initPacketCodec(channel);
        } else {
            channel.pipeline().addLast(BedrockPacketCodec.NAME, new BedrockPacketCodec_v3());
        }
    }

    @Override
    protected void postInitChannel(Channel channel) {
        Direction direction = this.incoming ? Direction.CLIENT_BOUND : Direction.SERVER_BOUND;
        channel.pipeline().addBefore(BedrockPacketCodec.NAME, "proxy-outbound-capture", new ChannelOutboundHandlerAdapter() {
            @Override
            public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) throws Exception {
                ProxyPlayerSession player = context.channel().attr(ProxyPlayerSession.CAPTURE_SESSION).get();
                if (player != null && message instanceof BedrockPacketWrapper wrapper && wrapper.getPacketBuffer() != null) {
                    try {
                        player.captureEncoded(wrapper, direction);
                    } catch (RuntimeException e) {
                        log.warn("Could not capture encoded packet {}", wrapper.getPacketId(), e);
                    }
                }
                super.write(context, message, promise);
            }
        });

        channel.pipeline().addLast("proxy-exception-handler", new ChannelInboundHandlerAdapter() {
            @Override
            public void exceptionCaught(ChannelHandlerContext context, Throwable cause) {
                log.warn("Closing connection {} after a protocol error", context.channel().remoteAddress(), cause);
                context.close();
            }
        });
    }

    @Override
    protected BedrockPeer createPeer(Channel channel) {
        return new ProxyBedrockPeer(channel, this::createSession, this.transport);
    }

    @Override
    protected T createSession0(BedrockPeer peer, int subClientId) {
        return this.factory.apply(peer, subClientId);
    }

    @Override
    protected void initSession(T session) {
        this.initializer.accept(session);
    }
}
