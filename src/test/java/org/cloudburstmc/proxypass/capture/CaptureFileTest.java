package org.cloudburstmc.proxypass.capture;

import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.protocol.bedrock.packet.TextPacket;
import org.cloudburstmc.proxypass.Configuration;
import org.cloudburstmc.proxypass.ProxyPass;
import org.cloudburstmc.proxypass.network.bedrock.logging.SessionLogger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CaptureFileTest {

    private static final CaptureHeader HEADER =
            new CaptureHeader("Steve", "123", "1.26.60", 2225, Instant.parse("2026-11-28T01:00:00Z"));

    @Test
    void roundTripsHeadersAndPackets(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("capture.jsonl");
        CapturedPacket chat = text("line one\nline \"two\"");
        CapturedPacket unreadable = new CapturedPacket(HEADER.start(), CapturedPacket.Direction.CLIENT_BOUND,
                58, "LevelChunkPacket", new byte[0], null, true,
                new CapturedPacket.Observation(CapturedPacket.Stage.RECEIVED, 42, 1, 2, PacketRecipient.CLIENT, false));

        CaptureFile.write(path, HEADER, List.of(chat, unreadable));
        CaptureFile.Capture capture = CaptureFile.read(path);

        assertEquals(3, Files.readAllLines(path).size(), "a header and one line per packet");
        assertEquals(HEADER, capture.header());
        assertEquals(2, capture.packets().size());
        CapturedPacket read = capture.packets().getFirst();
        assertEquals(chat.time(), read.time());
        assertEquals(chat.direction(), read.direction());
        assertEquals(9, read.id());
        assertEquals("TextPacket", read.name());
        assertArrayEquals(chat.bytes(), read.bytes());
        assertEquals(ProxyPass.JSON_MAPPER.readTree(chat.json()), ProxyPass.JSON_MAPPER.readTree(read.json()));
        assertFalse(read.blocked());
        assertNull(read.observation(), "older records have no stage or header metadata");

        CapturedPacket second = capture.packets().get(1);
        assertNull(second.json());
        assertTrue(second.blocked());
        assertEquals(unreadable.observation(), second.observation());
        assertEquals(CapturedPacket.Direction.CLIENT_BOUND, second.direction());
    }

    @Test
    void refusesFilesThatAreNotCaptures(@TempDir Path dir) throws Exception {
        Path notACapture = dir.resolve("log.jsonl");
        Files.writeString(notACapture, "{\"hello\":1}\n");
        assertThrows(IOException.class, () -> CaptureFile.read(notACapture));

        Path newer = dir.resolve("newer.jsonl");
        Files.writeString(newer, "{\"proxypass\":99}\n");
        IOException error = assertThrows(IOException.class, () -> CaptureFile.read(newer));
        assertTrue(error.getMessage().contains("newer"));

        Path broken = dir.resolve("broken.jsonl");
        CaptureFile.write(broken, HEADER, List.of(text("hi")));
        String packetLine = Files.readAllLines(broken).get(1);
        Files.writeString(broken, "not json\n" + packetLine + "\n", StandardOpenOption.APPEND);
        error = assertThrows(IOException.class, () -> CaptureFile.read(broken));
        assertTrue(error.getMessage().contains("Line 3"), error.getMessage());
    }

    @Test
    void reportsProgressAndStopsWhenInterrupted(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("big.jsonl");
        List<CapturedPacket> packets = new ArrayList<>();
        for (int i = 0; i < 2000; i++) {
            packets.add(text("packet " + i));
        }

        CaptureFile.write(path, HEADER, packets);

        List<Double> progress = new ArrayList<>();
        CaptureFile.read(path, Integer.MAX_VALUE, progress::add);
        assertFalse(progress.isEmpty());
        assertEquals(1.0, progress.getLast(), 0.001);
        assertTrue(progress.size() <= 100, "told once a percent, not once a packet: " + progress.size());

        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, () -> CaptureFile.read(path));
        } finally {
            assertTrue(Thread.interrupted(), "the interrupt is left set for the caller");
        }
    }

    @Test
    void keepsOnlyTheNewestPacketsWhenAsked(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("big.jsonl");
        List<CapturedPacket> packets = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            packets.add(text("packet " + i));
        }

        CaptureFile.write(path, HEADER, packets);

        CaptureFile.Capture capture = CaptureFile.read(path, 10, ignored -> {});

        assertEquals(10, capture.packets().size());
        assertEquals(40, capture.skipped());
        String oldest = capture.packets().getFirst().json();
        assertNotNull(oldest);
        assertTrue(oldest.contains("packet 40"));
    }

    @Test
    void leavesOutTheLastLineOfALogStillBeingWritten(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("live.jsonl");
        CaptureFile.write(path, HEADER, List.of(text("one"), text("two"), text("thé end")));

        byte[] bytes = Files.readAllBytes(path);
        byte[] accent = "é".getBytes(StandardCharsets.UTF_8);
        int cut = lastIndexOf(bytes, accent) + 1;
        Files.write(path, Arrays.copyOf(bytes, cut));

        CaptureFile.Capture capture = CaptureFile.read(path);

        assertEquals(2, capture.packets().size(), "the cut-off packet is left out");
        String last = capture.packets().getLast().json();
        assertNotNull(last);
        assertTrue(last.contains("two"));
    }

    @Test
    void sessionLogsAreCapturesTheUiCanOpen(@TempDir Path dir) throws Exception {
        Configuration configuration = Configuration.load(new ByteArrayInputStream("""
                proxy: {host: 0.0.0.0, port: 19122}
                destination: {host: 127.0.0.1, port: 19132}
                packets: {log: file}
                """.getBytes(StandardCharsets.UTF_8)));

        SessionLogger logger = new SessionLogger(configuration, dir, HEADER);
        try (logger) {
            logger.start();
            logger.log(text("hello"), new TextPacket());
        }
        logger.log(text("after close"), new TextPacket());

        Path log = dir.resolve("Steve-" + HEADER.start().toEpochMilli()).resolve("packets.jsonl");
        CaptureFile.Capture capture = CaptureFile.read(log);

        assertEquals(HEADER, capture.header());
        assertEquals(1, capture.packets().size(), "nothing is logged after close");
        assertEquals("TextPacket", capture.packets().getFirst().name());
    }

    @Test
    void loggingOffLogsNothing(@TempDir Path dir) throws Exception {
        Configuration configuration = Configuration.load(new ByteArrayInputStream("""
                proxy: {host: 0.0.0.0, port: 19122}
                destination: {host: 127.0.0.1, port: 19132}
                packets: {log: off}
                """.getBytes(StandardCharsets.UTF_8)));

        try (SessionLogger logger = new SessionLogger(configuration, dir, HEADER)) {
            logger.start();

            assertFalse(logger.isLoggingPackets());
            assertFalse(Files.exists(logger.getDirectory().resolve("packets.jsonl")));
        }
    }

    private static CapturedPacket text(String message) {
        TextPacket packet = new TextPacket();
        packet.setType(TextPacket.Type.CHAT);
        packet.setMessage(message);
        packet.setSourceName("Steve");
        packet.setXuid("");
        packet.setPlatformChatId("");

        return new CapturedPacket(HEADER.start().plusMillis(250), CapturedPacket.Direction.SERVER_BOUND, 9,
                "TextPacket", new byte[]{9, 1, 2, -1}, ProxyPass.JSON_MAPPER.writeValueAsString(packet), false);
    }

    private static int lastIndexOf(byte[] bytes, byte[] part) {
        for (int i = bytes.length - part.length; i >= 0; i--) {
            if (Arrays.equals(bytes, i, i + part.length, part, 0, part.length)) {
                return i;
            }
        }

        throw new IllegalArgumentException("Not found");
    }
}
