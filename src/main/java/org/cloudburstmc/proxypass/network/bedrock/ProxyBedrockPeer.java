package org.cloudburstmc.proxypass.network.bedrock;

import edu.umd.cs.findbugs.annotations.NonNull;
import io.netty.channel.Channel;
import org.cloudburstmc.protocol.bedrock.BedrockPeer;
import org.cloudburstmc.protocol.bedrock.BedrockSessionFactory;
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.*;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.util.PacketFlag;
import org.cloudburstmc.protocol.common.util.Zlib;
import org.cloudburstmc.proxypass.network.Transport;

import javax.crypto.SecretKey;
import java.util.Objects;

public class ProxyBedrockPeer extends BedrockPeer {

    private static final ThreadLocal<Reception> RECEPTION = new ThreadLocal<>();

    private final Transport transport;

    public ProxyBedrockPeer(Channel channel, BedrockSessionFactory factory, Transport transport) {
        super(channel, factory);
        this.transport = Objects.requireNonNull(transport, "transport");
    }

    public static Reception currentReception() {
        return RECEPTION.get();
    }

    public static void duringReception(Reception reception, Runnable action) {
        Reception previous = RECEPTION.get();
        RECEPTION.set(reception);
        try {
            action.run();
        } finally {
            if (previous == null) {
                RECEPTION.remove();
            } else {
                RECEPTION.set(previous);
            }
        }
    }

    @Override
    public void sendPacket(int senderClientId, int targetClientId, BedrockPacket packet) {
        Reception reception = currentReception();
        if (reception == null) {
            super.sendPacket(senderClientId, targetClientId, packet);
            return;
        }

        BedrockPacketWrapper wrapper = BedrockPacketWrapper.create(0, senderClientId, targetClientId, packet, null);
        wrapper.setFlag(reception);
        super.sendPacket(wrapper);
    }

    @Override
    public void setCompression(PacketCompressionAlgorithm algorithm) {
        Objects.requireNonNull(algorithm, "algorithm");
        if (this.transport == Transport.RAKNET) {
            super.setCompression(algorithm);
            return;
        }

        CompressionStrategy strategy = switch (algorithm) {
            case ZLIB -> new SimpleCompressionStrategy(new ZlibCompression(Zlib.RAW));
            case SNAPPY -> new SimpleCompressionStrategy(new SnappyCompression());
            case NONE -> new SimpleCompressionStrategy(new NoopCompression());
        };

        super.setCompression(strategy);
    }

    @Override
    public void enableEncryption(@NonNull SecretKey key) {
        Objects.requireNonNull(key, "key");
        if (this.transport.supportsPacketEncryption()) {
            super.enableEncryption(key);
        }
    }

    public record Reception(long id, Class<? extends BedrockPacket> packetType) implements PacketFlag {
    }
}
