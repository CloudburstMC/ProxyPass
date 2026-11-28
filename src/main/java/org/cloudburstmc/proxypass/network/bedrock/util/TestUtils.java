package org.cloudburstmc.proxypass.network.bedrock.util;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.ByteBufUtil;
import lombok.experimental.UtilityClass;
import lombok.extern.log4j.Log4j2;
import org.cloudburstmc.protocol.bedrock.BedrockSession;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.codec.PacketSerializeException;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.*;

import java.util.Objects;
import java.util.Set;

@Log4j2
@UtilityClass
public class TestUtils {

    private static final Set<Class<?>> IGNORE_BUFFER_TEST = Set.of(
            SetEntityDataPacket.class,
            AddEntityPacket.class,
            AddItemEntityPacket.class,
            AddPlayerPacket.class,
            AvailableCommandsPacket.class,
            ClientCacheMissResponsePacket.class,
            LoginPacket.class,
            CompressedBiomeDefinitionListPacket.class
    );

    public static void testPacket(BedrockSession session, BedrockPacketWrapper wrapper) {
        BedrockPacket packet = wrapper.getPacket();
        if (packet instanceof UnknownPacket) {
            return;
        }

        String name = packet.getClass().getSimpleName();
        int packetId = session.getCodec().getPacketDefinition(packet.getClass()).getId();
        ByteBuf original = wrapper.getPacketBuffer();
        ByteBuf originalBuffer = original.slice(original.readerIndex() + wrapper.getHeaderLength(), original.readableBytes() - wrapper.getHeaderLength());

        ByteBuf buffer = ByteBufAllocator.DEFAULT.ioBuffer();
        try {
            BedrockCodecHelper helper = session.getPeer().getCodecHelper();
            session.getCodec().tryEncode(helper, buffer, packet);

            boolean buffersDiffer = !IGNORE_BUFFER_TEST.contains(packet.getClass()) && !originalBuffer.equals(buffer);
            if (buffersDiffer) {
                log.warn("Packet's buffers not equal for {}:\n Original  : {}\nRe-encoded : {}", name, ByteBufUtil.hexDump(originalBuffer), ByteBufUtil.hexDump(buffer));
            }

            BedrockPacket packet2 = session.getCodec().tryDecode(helper, buffer, packetId);
            if (!Objects.equals(packet, packet2)) {
                log.warn("Packet's instances not equal:\n Original  : {}\nRe-encoded : {}", packet, packet2);
            } else if (buffersDiffer) {
                log.info("Packet instances equal but buffers not equal for {}:", name);
            }
        } catch (PacketSerializeException e) {
            log.warn("Unable to re-encode {} for testing", name, e);
        } finally {
            buffer.release();
        }
    }
}
