package org.cloudburstmc.proxypass.network.bedrock.logging;

import lombok.Getter;
import lombok.extern.log4j.Log4j2;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.proxypass.Configuration;
import org.cloudburstmc.proxypass.ProxyPass;
import org.cloudburstmc.proxypass.capture.CaptureFile;
import org.cloudburstmc.proxypass.capture.CaptureHeader;
import org.cloudburstmc.proxypass.capture.CapturedPacket;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * A session's files: its packets as a capture in packets.jsonl, which the window opens, and the
 * login data and skins. Packets are written on the proxy's capture thread only.
 */
@Log4j2
public class SessionLogger implements AutoCloseable {

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
            .withZone(ZoneId.systemDefault());
    private static final long FLUSH_INTERVAL_MS = 2000;

    @Getter
    private final Path directory;
    private final CaptureHeader header;
    private final boolean toFile;
    private final boolean toConsole;

    private CaptureFile.Writer writer;
    private long lastFlush;
    private boolean closed;

    public SessionLogger(Configuration configuration, Path sessionsDir, CaptureHeader header) {
        this.directory = sessionsDir.resolve(header.player() + '-' + header.start().toEpochMilli());
        this.header = header;
        this.toFile = configuration.getPackets().getLog().toFile();
        this.toConsole = configuration.getPackets().getLog().toConsole();
    }

    public boolean isLoggingPackets() {
        return this.toFile || this.toConsole;
    }

    public void start() {
        if (!this.toFile) {
            return;
        }

        Path path = this.directory.resolve("packets.jsonl");
        try {
            Files.createDirectories(this.directory);
            this.writer = new CaptureFile.Writer(path, this.header);
            this.lastFlush = System.currentTimeMillis();
            log.debug("Logging packets to {}", path);
        } catch (IOException e) {
            log.error("Unable to log packets to {}", path, e);
        }
    }

    public void log(CapturedPacket captured, BedrockPacket packet) {
        if (this.closed) {
            return;
        }

        if (this.toConsole) {
            CapturedPacket.Observation observed = captured.observation();
            String stage = observed == null ? "" : " [" + observed.stage() + " #" + observed.correlation() + "]";
            String direction = captured.direction() == CapturedPacket.Direction.CLIENT_BOUND ? "CLIENT BOUND" : "SERVER BOUND";
            String blocked = captured.blocked() ? " [BLOCKED]" : "";
            boolean encodedWithoutFields = observed != null && observed.stage() == CapturedPacket.Stage.ENCODED && captured.json() == null;
            System.out.printf("[%s] [%s]%s%s - %s%n", CLOCK.format(captured.time()), direction, stage, blocked, encodedWithoutFields ? captured.name() : packet);
        }

        if (this.writer != null) {
            try {
                this.writer.write(captured);
                long now = System.currentTimeMillis();
                if (now - this.lastFlush >= FLUSH_INTERVAL_MS) {
                    this.writer.flush();
                    this.lastFlush = now;
                }
            } catch (IOException e) {
                log.error("Unable to log a packet to {}, logging stopped", this.directory, e);
                this.closeWriter();
            }
        }
    }

    @Override
    public void close() {
        if (!this.closed) {
            this.closed = true;
            this.closeWriter();
        }
    }

    private void closeWriter() {
        if (this.writer != null) {
            try {
                this.writer.close();
            } catch (IOException e) {
                log.error("Unable to finish the packet log in {}", this.directory, e);
            }

            this.writer = null;
        }
    }

    public void saveImage(String name, BufferedImage image) {
        try (OutputStream stream = this.open(name + ".png")) {
            ImageIO.write(image, "png", stream);
        } catch (IOException e) {
            throw new IllegalStateException("Unable to save " + name + ".png", e);
        }
    }

    public void saveJson(String name, Object object) throws IOException {
        try (OutputStream stream = this.open(name + ".json")) {
            ProxyPass.JSON_MAPPER.writerWithDefaultPrettyPrinter().writeValue(stream, object);
        }
    }

    public void saveJson(String name, byte[] json) {
        try (OutputStream stream = this.open(name + ".json")) {
            stream.write(json);
        } catch (IOException e) {
            throw new IllegalStateException("Unable to save " + name + ".json", e);
        }
    }

    private OutputStream open(String file) throws IOException {
        Files.createDirectories(this.directory);
        return Files.newOutputStream(this.directory.resolve(file));
    }
}
