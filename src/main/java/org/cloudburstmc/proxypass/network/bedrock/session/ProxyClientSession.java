package org.cloudburstmc.proxypass.network.bedrock.session;

import io.netty.buffer.ByteBuf;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.log4j.Log4j2;
import org.cloudburstmc.protocol.bedrock.BedrockClientSession;
import org.cloudburstmc.protocol.bedrock.BedrockPeer;
import org.cloudburstmc.protocol.bedrock.BedrockSession;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.DisconnectPacket;
import org.cloudburstmc.protocol.bedrock.packet.UnknownPacket;
import org.cloudburstmc.protocol.common.PacketSignal;
import org.cloudburstmc.proxypass.ProxyPass;
import org.cloudburstmc.proxypass.capture.CapturedPacket;
import org.cloudburstmc.proxypass.network.bedrock.util.TestUtils;

@Getter
@Log4j2
public class ProxyClientSession extends BedrockClientSession {

    private final ProxyPass proxyPass;

    @Setter
    private volatile BedrockSession sendSession;
    @Setter
    private volatile ProxyPlayerSession player;

    public ProxyClientSession(BedrockPeer peer, int subClientId, ProxyPass proxyPass) {
        super(peer, subClientId);
        this.proxyPass = proxyPass;
    }

    @Override
    protected void onPacket(BedrockPacketWrapper wrapper) {
        BedrockPacket packet = wrapper.getPacket();

        if (packet instanceof DisconnectPacket disconnectPacket && this.player != null) {
            log.info("Player {} ({}) was disconnected with reason {} and kick message {}",
                    this.player.getIdentityData().displayName, this.player.getIdentityData().xuid,
                    disconnectPacket.getReason().name(), disconnectPacket.getKickMessage()
            );
            this.player.capture(wrapper, CapturedPacket.Direction.CLIENT_BOUND, false);
            this.player.disconnect(this, disconnectPacket.getKickMessage(), disconnectPacket.isMessageSkipped());
            return;
        }

        boolean blocked = this.proxyPass.isBlockedPacket(packet.getClass());
        if (this.player != null) {
            this.player.capture(wrapper, CapturedPacket.Direction.CLIENT_BOUND, blocked);
        }

        if (blocked) {
            return;
        }

        if (this.proxyPass.getConfiguration().getPackets().isTestCodec()) {
            TestUtils.testPacket(this, wrapper);
        }

        if (this.packetHandler == null) {
            log.warn("Received packet without a packet handler for {}:{}: {}", this.getSocketAddress(), this.subClientId, packet);
        } else if (this.packetHandler.handlePacket(packet) == PacketSignal.UNHANDLED && this.sendSession != null) {
            ByteBuf buffer = wrapper.getPacketBuffer()
                    .retainedSlice()
                    .skipBytes(wrapper.getHeaderLength());

            UnknownPacket sendPacket = new UnknownPacket();
            sendPacket.setPayload(buffer);
            sendPacket.setPacketId(wrapper.getPacketId());
            this.sendSession.sendPacket(sendPacket);
        }
    }
}
