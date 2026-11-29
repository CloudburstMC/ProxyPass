package org.cloudburstmc.proxypass;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.cloudburstmc.netty.channel.nethernet.signaling.HttpSignalingSettings;
import org.cloudburstmc.netty.channel.nethernet.signaling.HttpSignalingSettings.Scheme;
import org.cloudburstmc.proxypass.network.ChainOnlyTrust;
import org.cloudburstmc.proxypass.network.Transport;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

import javax.annotation.Nullable;
import java.io.*;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

@Getter
@Setter
@ToString
public class Configuration {

    @JsonProperty("transport")
    private Transport transport = Transport.NETHERNET;
    @JsonProperty("proxy")
    private Address proxy = Address.of("0.0.0.0", 19122);
    @JsonProperty("destination")
    private Address destination = Address.of("127.0.0.1", 19132);
    @JsonProperty("max-clients")
    private int maxClients = 0;

    @JsonProperty("nethernet")
    private NetherNet nethernet = new NetherNet();
    @JsonProperty("account")
    private AccountSettings account = new AccountSettings();
    @JsonProperty("packets")
    private PacketSettings packets = new PacketSettings();

    public static Configuration loadOrCreate(Path path) throws IOException {
        if (!Files.isRegularFile(path)) {
            new Configuration().save(path);
        }

        return load(path);
    }

    public static Configuration load(Path path) throws IOException {
        try (BufferedReader reader = Files.newBufferedReader(path)) {
            return load(reader);
        }
    }

    public static Configuration load(InputStream stream) throws IOException {
        return load(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }

    private static Configuration load(Reader reader) throws IOException {
        ObjectReader yaml = ProxyPass.YAML_MAPPER.readerFor(Configuration.class)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

        Configuration configuration;
        try {
            configuration = yaml.readValue(reader);
        } catch (JacksonException e) {
            throw new IOException(describe(e), e);
        }

        if (configuration == null) {
            throw new IOException("config.yml is empty");
        }

        configuration.validate();
        return configuration;
    }

    private static String describe(JacksonException e) {
        String path = e.getPath().stream()
                .map(reference -> reference.getPropertyName() != null ? reference.getPropertyName() : "[" + reference.getIndex() + "]")
                .collect(Collectors.joining("."))
                .replace(".[", "[");
        if (path.isEmpty()) {
            return "config.yml is not valid YAML: " + e.getOriginalMessage();
        }

        if (e instanceof UnrecognizedPropertyException) {
            return "config.yml has no setting " + path;
        }

        return "config.yml has a problem at " + path + ": " + e.getOriginalMessage();
    }

    public void save(Path path) throws IOException {
        Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
        Files.writeString(temporary, this.toYaml());
        try {
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    String toYaml() {
        return """
                # Rewritten by ProxyPass, so comments added here are not kept

                # nethernet or raknet
                transport: %s

                # Where Minecraft connects. NetherNet needs a LAN address or 0.0.0.0
                proxy:
                  host: %s
                  port: %d

                destination:
                  host: %s
                  port: %d
                  # NetherNet only: auto, http or https
                  signaling-scheme: %s
                  # NetherNet only: trust only the server with this key
                  %s

                # 0 for no limit
                max-clients: %d

                nethernet:
                  identity-file: %s
                  # Off lets clients join without Xbox authentication
                  verify-client-authentication: %b
                  # Serve signaling over HTTPS
                  %s
                  %s

                account:
                  # Join with your Xbox account; off joins as the player, unauthenticated
                  online-mode: %b
                  # Keep signed-in accounts in auth.json
                  remember: %b
                  # Gamertag or XUID of the saved account to use; blank for the first
                  default: %s

                packets:
                  # off, file, console or both
                  log: %s
                  # Show chunk and subchunk outlines for all connected players
                  chunk-borders: %b
                  # Box and label each nearby entity with its type and runtime ID
                  entity-boxes: %b
                  # Hide the server's resource packs from the client
                  ignore-resource-packs: %b
                  # Off makes the server send whole chunks instead of cache IDs
                  client-cache: %b
                  # Passed on but not logged or shown
                  hidden:%s
                  # Dropped in both directions
                  blocked:%s
                  # Re-encode each packet and warn when it differs
                  test-codec: %b
                """.formatted(
                this.transport.identifier(),
                string(this.proxy.host), this.proxy.port,
                string(this.destination.host), this.destination.port,
                string(this.destination.signalingScheme),
                optional("server-public-key", this.destination.serverPublicKey, ""),
                this.maxClients,
                string(this.nethernet.identityFile), this.nethernet.verifyClientAuthentication,
                optional("tls-certificate", this.nethernet.tlsCertificate, "nethernet/certificate.pem"),
                optional("tls-private-key", this.nethernet.tlsPrivateKey, "nethernet/private-key.pem"),
                this.account.onlineMode, this.account.remember, string(this.account.defaultName),
                this.packets.log.name().toLowerCase(Locale.ROOT), this.packets.chunkBorders, this.packets.entityBoxes,
                this.packets.ignoreResourcePacks,
                this.packets.clientCache,
                list(this.packets.hidden), list(this.packets.blocked),
                this.packets.testCodec);
    }

    private static String string(String value) {
        return ProxyPass.JSON_MAPPER.writeValueAsString(value);
    }

    private static String optional(String key, @Nullable String value, String example) {
        return value == null ? "# " + key + ": " + string(example) : key + ": " + string(value);
    }

    private static String list(Set<String> names) {
        if (names.isEmpty()) {
            return " []";
        }

        return new TreeSet<>(names).stream()
                .map(name -> "\n    - " + (name.matches("\\w+") ? name : string(name)))
                .collect(Collectors.joining());
    }

    private void validate() throws IOException {
        boolean incomplete = this.transport == null || this.nethernet == null || this.account == null || this.packets == null || this.packets.log == null;
        if (incomplete || this.maxClients < 0) {
            throw new IOException("Invalid proxy configuration");
        }

        validateAddress(this.proxy);
        validateAddress(this.destination);

        InetAddress listener = this.proxy.getAddress().getAddress();
        if (this.transport == Transport.NETHERNET && listener != null && listener.isLoopbackAddress()) {
            throw new IOException("NetherNet cannot accept retail clients on a loopback address. Set proxy.host to a local network address or 0.0.0.0");
        }

        NetherNet settings = this.nethernet;
        boolean noIdentity = settings.identityFile == null || settings.identityFile.isBlank();
        boolean unpairedTls = (settings.tlsCertificate == null) != (settings.tlsPrivateKey == null);
        if (noIdentity || unpairedTls) {
            throw new IOException("NetherNet requires an identity path and paired TLS certificate and key paths");
        }
    }

    private static void validateAddress(Address address) throws IOException {
        boolean noHost = address == null || address.host == null || address.host.isBlank();
        if (noHost || address.port < 1 || address.port > 65535) {
            throw new IOException("Every endpoint requires a host and a valid port");
        }

        try {
            address.signalingSettings();
        } catch (IllegalArgumentException | NullPointerException failure) {
            throw new IOException("Signaling scheme must be auto, http or https", failure);
        }
    }

    @Getter
    @ToString
    public static class Address {

        @JsonProperty("host")
        private String host;
        @JsonProperty("port")
        private int port;
        @JsonProperty("signaling-scheme")
        private String signalingScheme = "auto";
        @JsonProperty("server-public-key")
        private String serverPublicKey;

        @JsonIgnore
        @ToString.Exclude
        private volatile HttpSignalingSettings signalingSettings;

        public static Address of(String host, int port) {
            Address address = new Address();
            address.host = host;
            address.port = port;
            return address;
        }

        public InetSocketAddress getAddress() {
            return new InetSocketAddress(host, port);
        }

        public Address withEndpoint(String host, int port) {
            Address address = of(host, port);
            address.signalingScheme = this.signalingScheme;
            address.serverPublicKey = this.serverPublicKey;
            return address;
        }

        public HttpSignalingSettings signalingSettings() {
            HttpSignalingSettings settings = this.signalingSettings;
            if (settings == null) {
                this.signalingSettings = settings = HttpSignalingSettings.DEFAULT
                        .withSslContext(ChainOnlyTrust.CONTEXT)
                        .withScheme(Scheme.valueOf(this.signalingScheme.toUpperCase(Locale.ROOT)));
            }

            return settings;
        }
    }

    @Getter
    @ToString
    public static class NetherNet {

        @JsonProperty("identity-file")
        private String identityFile = "nethernet/identity.pem";
        @JsonProperty("verify-client-authentication")
        private boolean verifyClientAuthentication = true;
        @JsonProperty("tls-certificate")
        private String tlsCertificate;
        @JsonProperty("tls-private-key")
        private String tlsPrivateKey;
    }

    @Getter
    @Setter
    @ToString
    public static class AccountSettings {

        @JsonProperty("online-mode")
        private boolean onlineMode = true;
        @JsonProperty("remember")
        private boolean remember = true;
        @JsonProperty("default")
        private String defaultName = "";
    }

    @Getter
    @Setter
    @ToString
    public static class PacketSettings {

        @JsonProperty("log")
        private volatile PacketLog log = PacketLog.FILE;
        @JsonProperty("chunk-borders")
        private volatile boolean chunkBorders;
        @JsonProperty("entity-boxes")
        private volatile boolean entityBoxes;
        @JsonProperty("ignore-resource-packs")
        private volatile boolean ignoreResourcePacks = false;
        @JsonProperty("client-cache")
        private volatile boolean clientCache = true;
        @JsonProperty("hidden")
        private volatile Set<String> hidden = Set.of("NetworkStackLatencyPacket", "LevelChunkPacket",
                "MovePlayerPacket", "PlayerAuthInputPacket", "NetworkChunkPublisherUpdatePacket",
                "ClientCacheBlobStatusPacket", "ClientCacheMissResponsePacket");
        @JsonProperty("blocked")
        private volatile Set<String> blocked = Set.of();
        @JsonProperty("test-codec")
        private boolean testCodec = false;
    }

    @Accessors(fluent = true)
    @Getter
    @RequiredArgsConstructor
    public enum PacketLog {
        @JsonProperty("off")
        OFF(false, false),
        @JsonProperty("file")
        FILE(true, false),
        @JsonProperty("console")
        CONSOLE(false, true),
        @JsonProperty("both")
        BOTH(true, true);

        private final boolean toFile;
        private final boolean toConsole;
    }
}
