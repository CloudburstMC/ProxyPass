package org.cloudburstmc.proxypass;

import org.cloudburstmc.netty.channel.nethernet.signaling.HttpSignalingSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ConfigurationTest {

    @Test
    void writesTheDefaultConfigurationWhenThereIsNone(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("config.yml");

        Configuration configuration = Configuration.loadOrCreate(path);

        assertTrue(Files.readString(path).contains("# 0 for no limit"));
        assertTrue(configuration.getAccount().isOnlineMode());
        assertEquals(Configuration.PacketLog.FILE, configuration.getPackets().getLog());
        assertFalse(configuration.getPackets().isIgnoreResourcePacks());
        assertFalse(configuration.getPackets().isChunkBorders());
        assertTrue(configuration.getPackets().getBlocked().isEmpty());
        assertTrue(configuration.getPackets().getHidden().contains("LevelChunkPacket"));
    }

    @Test
    void changingTheEndpointKeepsTheSignalingSettings() throws Exception {
        Configuration configuration = load("""
                proxy: {host: 0.0.0.0, port: 19122}
                destination: {host: play.example.net, port: 19132, signaling-scheme: https, server-public-key: KEY}
                """);

        Configuration.Address moved = configuration.getDestination().withEndpoint("other.example.net", 19133);

        assertEquals("other.example.net", moved.getHost());
        assertEquals(19133, moved.getPort());
        assertEquals("https", moved.getSignalingScheme());
        assertEquals("KEY", moved.getServerPublicKey());
        assertEquals(HttpSignalingSettings.Scheme.HTTPS, moved.signalingSettings().scheme());
    }

    @Test
    void sharesOneSignalingSettingsPerAddress() throws Exception {
        Configuration.Address destination = load("""
                proxy: {host: 0.0.0.0, port: 19122}
                destination: {host: play.example.net, port: 19132}
                """).getDestination();

        assertSame(destination.signalingSettings(), destination.signalingSettings());
    }

    @Test
    void readsEachSection() throws Exception {
        Configuration configuration = load("""
                proxy: {host: 0.0.0.0, port: 19122}
                destination: {host: play.example.net, port: 19132}
                account: {online-mode: false, remember: false, default: Steve}
                packets:
                  log: off
                  hidden: [LevelChunkPacket]
                  blocked: [TextPacket]
                  test-codec: true
                """);

        assertFalse(configuration.getAccount().isOnlineMode());
        assertFalse(configuration.getAccount().isRemember());
        assertEquals("Steve", configuration.getAccount().getDefaultName());
        assertEquals(Configuration.PacketLog.OFF, configuration.getPackets().getLog());
        assertEquals(Set.of("LevelChunkPacket"), configuration.getPackets().getHidden());
        assertEquals(Set.of("TextPacket"), configuration.getPackets().getBlocked());
        assertTrue(configuration.getPackets().isTestCodec());
    }

    @Test
    void savesWhatItLoadsWithItsComments(@TempDir Path dir) throws Exception {
        Configuration configuration = load("""
                transport: raknet
                proxy: {host: 192.168.1.5, port: 19133}
                destination: {host: play.example.net, port: 19134, signaling-scheme: https, server-public-key: KEY}
                max-clients: 4
                nethernet: {tls-certificate: cert.pem, tls-private-key: key.pem}
                account: {online-mode: false, remember: false, default: "Steve \\"S\\" #1"}
                packets:
                  log: both
                  ignore-resource-packs: true
                  chunk-borders: true
                  hidden: []
                  blocked: [TextPacket, SetTimePacket]
                """);
        Path path = dir.resolve("config.yml");

        configuration.save(path);
        Configuration saved = Configuration.load(path);

        assertEquals(configuration.toString(), saved.toString());
        assertTrue(saved.getPackets().isChunkBorders());
        String text = Files.readString(path);
        assertTrue(text.contains("# 0 for no limit"), "the comments are written");
        assertTrue(text.indexOf("SetTimePacket") < text.indexOf("TextPacket"), "lists are written sorted");
    }

    @Test
    void savingCommentsOutOptionalSettingsThatAreNotSet(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("config.yml");

        new Configuration().save(path);

        String text = Files.readString(path);
        assertTrue(text.contains("# server-public-key:"), text);
        assertTrue(text.contains("# tls-certificate:"), text);
        assertNull(Configuration.load(path).getDestination().getServerPublicKey());
    }

    @Test
    void namesAnUnknownSetting() {
        IOException error = assertThrows(IOException.class, () -> load("""
                proxy: {host: 0.0.0.0, port: 19122}
                destination: {host: play.example.net, port: 19132}
                hidden-packets: [LevelChunkPacket]
                """));

        assertEquals("config.yml has no setting hidden-packets", error.getMessage());
    }

    @Test
    void namesWhereInASectionTheProblemIs() {
        IOException error = assertThrows(IOException.class, () -> load("""
                proxy: {host: 0.0.0.0, port: 19122}
                destination: {host: play.example.net, port: 19132}
                packets: {log: everywhere}
                """));

        assertTrue(error.getMessage().contains("at packets.log"), error.getMessage());
    }

    @Test
    void refusesAnUnknownSignalingScheme() {
        assertThrows(IOException.class, () -> load("""
                proxy: {host: 0.0.0.0, port: 19122}
                destination: {host: play.example.net, port: 19132, signaling-scheme: gopher}
                """));
    }

    private static Configuration load(String yaml) throws Exception {
        return Configuration.load(new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)));
    }
}
