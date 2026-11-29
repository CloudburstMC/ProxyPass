package org.cloudburstmc.proxypass.capture;

import lombok.experimental.UtilityClass;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.proxypass.ProxyPass;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.JsonNode;

import javax.annotation.Nonnull;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleConsumer;

/**
 * Session captures as JSON lines: a header, then one packet per line. Session logs use it, and the
 * window saves and opens it.
 * <pre>
 * {"proxypass":1,"player":"Steve","xuid":"123","minecraftVersion":"1.26.60","protocolVersion":2225,"start":"..."}
 * {"time":"...","direction":"client_bound","id":9,"name":"TextPacket","blocked":false,
 *  "observation":{"stage":"RECEIVED","correlation":10,...},"bytes":"CQ...","packet":{...}}
 * </pre>
 */
@UtilityClass
public class CaptureFile {

    public static final int FORMAT = 1;

    public static void write(Path path, CaptureHeader header, Iterable<CapturedPacket> packets) throws IOException {
        try (Writer writer = new Writer(path, header)) {
            for (CapturedPacket packet : packets) {
                writer.write(packet);
            }
        }
    }

    public static Capture read(Path path) throws IOException {
        return read(path, Integer.MAX_VALUE, ignored -> {});
    }

    /**
     * Reads a capture, stopping with an {@link InterruptedIOException} if the thread is interrupted.
     *
     * @param keep     The most packets to keep: past it, the oldest are left out and counted as skipped
     * @param progress Told how much of the file has been read, from 0 to 1, each time it grows by a percent
     */
    public static Capture read(Path path, int keep, DoubleConsumer progress) throws IOException {
        long size = Math.max(1, Files.size(path));
        CountingInputStream input = new CountingInputStream(Files.newInputStream(path));
        InputStreamReader decoder = new InputStreamReader(input, StandardCharsets.UTF_8);
        try (BufferedReader reader = new BufferedReader(decoder)) {
            String first = reader.readLine();
            CaptureHeader header = header(first == null ? null : ProxyPass.JSON_MAPPER.readTree(first));

            ArrayDeque<CapturedPacket> packets = new ArrayDeque<>();
            int skipped = 0;
            int number = 1;
            int percent = 0;
            String line = reader.readLine();
            while (line != null) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("Stopped reading " + path.getFileName());
                }

                number++;
                String next = reader.readLine();
                if (!line.isBlank()) {
                    try {
                        packets.addLast(packet(ProxyPass.JSON_MAPPER.readTree(line)));
                        if (packets.size() > keep) {
                            packets.removeFirst();
                            skipped++;
                        }
                    } catch (JacksonException | IllegalArgumentException | NullPointerException e) {
                        if (next == null) {
                            break;
                        }

                        String where = "Line %d of %s".formatted(number, path.getFileName());
                        throw new IOException(where + " is not a captured packet", e);
                    }
                }

                int read = (int) (input.count * 100 / size);
                if (read > percent) {
                    percent = read;
                    progress.accept(Math.min(1, read / 100.0));
                }

                line = next;
            }

            return new Capture(header, List.copyOf(packets), skipped);
        } catch (JacksonException e) {
            throw new IOException(path.getFileName() + " is not a ProxyPass capture", e);
        }
    }

    private static CaptureHeader header(JsonNode node) throws IOException {
        if (node == null || !node.has("proxypass")) {
            throw new IOException("Not a ProxyPass capture: it has no header");
        }

        int format = node.get("proxypass").asInt();
        if (format > FORMAT) {
            throw new IOException("The capture is from a newer ProxyPass (format " + format + ")");
        }

        return new CaptureHeader(
                node.path("player").asString("Unknown"),
                node.path("xuid").asString(""),
                node.path("minecraftVersion").asString("Unknown"),
                node.path("protocolVersion").asInt(),
                Instant.parse(node.path("start").asString(Instant.EPOCH.toString()))
        );
    }

    private static CapturedPacket packet(JsonNode node) {
        JsonNode packet = node.get("packet");
        return new CapturedPacket(
                Instant.parse(node.get("time").asString()),
                CapturedPacket.Direction.valueOf(node.get("direction").asString().toUpperCase(Locale.ROOT)),
                node.get("id").asInt(),
                node.get("name").asString(),
                Base64.getDecoder().decode(node.path("bytes").asString("")),
                packet == null || packet.isNull() ? null : packet.toString(),
                node.path("blocked").asBoolean(false),
                observation(node.get("observation"))
        );
    }

    private static CapturedPacket.Observation observation(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }

        JsonNode recipient = node.path("recipient");
        return new CapturedPacket.Observation(
                CapturedPacket.Stage.valueOf(node.get("stage").asString()),
                node.get("correlation").asLong(),
                node.get("sender").asInt(),
                node.get("target").asInt(),
                recipient.isString() ? PacketRecipient.valueOf(recipient.asString()) : null,
                node.path("rawForward").asBoolean(false)
        );
    }

    /**
     * A capture read back.
     *
     * @param packets The packets kept, oldest first
     * @param skipped How many older packets were left out to keep the newest
     */
    public record Capture(CaptureHeader header, List<CapturedPacket> packets, int skipped) {
    }

    /**
     * Writes a capture as it happens. Not thread safe.
     */
    public static final class Writer implements Closeable {

        private final BufferedWriter out;

        public Writer(Path path, CaptureHeader header) throws IOException {
            this.out = Files.newBufferedWriter(path);
            this.line(generator -> {
                generator.writeStartObject();
                generator.writeNumberProperty("proxypass", FORMAT);
                generator.writeStringProperty("player", header.player());
                generator.writeStringProperty("xuid", header.xuid());
                generator.writeStringProperty("minecraftVersion", header.minecraftVersion());
                generator.writeNumberProperty("protocolVersion", header.protocolVersion());
                generator.writeStringProperty("start", header.start().toString());
                generator.writeEndObject();
            });
        }

        public void write(CapturedPacket packet) throws IOException {
            this.line(generator -> {
                generator.writeStartObject();
                generator.writeStringProperty("time", packet.time().toString());
                generator.writeStringProperty("direction", packet.direction().name().toLowerCase(Locale.ROOT));
                generator.writeNumberProperty("id", packet.id());
                generator.writeStringProperty("name", packet.name());
                generator.writeBooleanProperty("blocked", packet.blocked());
                this.writeObservation(generator, packet.observation());
                generator.writeStringProperty("bytes", Base64.getEncoder().encodeToString(packet.bytes()));
                generator.writeName("packet");
                if (packet.json() == null) {
                    generator.writeNull();
                } else {
                    generator.writeRawValue(packet.json());
                }
                generator.writeEndObject();
            });
        }

        public void flush() throws IOException {
            this.out.flush();
        }

        @Override
        public void close() throws IOException {
            this.out.close();
        }

        private void writeObservation(JsonGenerator generator, CapturedPacket.Observation observed) {
            if (observed == null) {
                return;
            }

            generator.writeName("observation");
            generator.writeStartObject();
            generator.writeStringProperty("stage", observed.stage().name());
            generator.writeNumberProperty("correlation", observed.correlation());
            generator.writeNumberProperty("sender", observed.sender());
            generator.writeNumberProperty("target", observed.target());
            if (observed.rawForward()) {
                generator.writeBooleanProperty("rawForward", true);
            }
            if (observed.recipient() != null) {
                generator.writeStringProperty("recipient", observed.recipient().name());
            }
            generator.writeEndObject();
        }

        private void line(Body body) throws IOException {
            StringWriter line = new StringWriter();
            try (JsonGenerator generator = ProxyPass.JSON_MAPPER.createGenerator(line)) {
                body.write(generator);
            } catch (JacksonException e) {
                throw new IOException("Unable to write a capture line", e);
            }

            this.out.append(line.getBuffer());
            this.out.newLine();
        }
    }

    /**
     * Counts the bytes read through it, for progress.
     */
    private static final class CountingInputStream extends FilterInputStream {

        private long count;

        CountingInputStream(InputStream input) {
            super(input);
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value >= 0) {
                this.count++;
            }

            return value;
        }

        @Override
        public int read(@Nonnull byte[] buffer, int offset, int length) throws IOException {
            int read = super.read(buffer, offset, length);
            if (read > 0) {
                this.count += read;
            }

            return read;
        }

        @Override
        public long skip(long length) throws IOException {
            long skipped = super.skip(length);
            this.count += skipped;
            return skipped;
        }
    }

    @FunctionalInterface
    private interface Body {
        void write(JsonGenerator generator);
    }
}
