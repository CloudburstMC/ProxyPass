package org.cloudburstmc.proxypass;

import com.formdev.flatlaf.FlatDarkLaf;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.util.ResourceLeakDetector;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.log4j.Log4j2;
import org.cloudburstmc.nbt.*;
import org.cloudburstmc.netty.channel.nethernet.NetherNetChannelFactory;
import org.cloudburstmc.netty.channel.nethernet.config.NetherChannelOption;
import org.cloudburstmc.netty.channel.nethernet.signaling.NetherNetHTTPClientSignaling;
import org.cloudburstmc.netty.channel.nethernet.signaling.NetherNetHTTPServerSignaling;
import org.cloudburstmc.netty.channel.nethernet.signaling.PongData;
import org.cloudburstmc.netty.channel.raknet.RakChannelFactory;
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption;
import org.cloudburstmc.netty.util.nethernet.OperatorIdentity;
import org.cloudburstmc.netty.util.nethernet.TokenTrust;
import org.cloudburstmc.protocol.bedrock.BedrockPong;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.codec.v2259.Bedrock_v2259;
import org.cloudburstmc.protocol.bedrock.data.EncodingSettings;
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.cloudburstmc.protocol.bedrock.util.ChainValidationResult;
import org.cloudburstmc.protocol.bedrock.util.EncryptionUtils;
import org.cloudburstmc.protocol.common.DefinitionRegistry;
import org.cloudburstmc.protocol.common.util.OptionalBoolean;
import org.cloudburstmc.proxypass.auth.Account;
import org.cloudburstmc.proxypass.auth.AuthHandler;
import org.cloudburstmc.proxypass.network.Transport;
import org.cloudburstmc.proxypass.network.bedrock.ProxyChannelInitializer;
import org.cloudburstmc.proxypass.network.bedrock.jackson.*;
import org.cloudburstmc.proxypass.network.bedrock.session.ProxyClientSession;
import org.cloudburstmc.proxypass.network.bedrock.session.ProxyPlayerSession;
import org.cloudburstmc.proxypass.network.bedrock.session.ProxyServerSession;
import org.cloudburstmc.proxypass.network.bedrock.session.UpstreamPacketHandler;
import org.cloudburstmc.proxypass.network.bedrock.util.NbtBlockDefinitionRegistry;
import org.cloudburstmc.proxypass.network.bedrock.util.NbtBlockDefinitionRegistry.NbtBlockDefinition;
import org.cloudburstmc.proxypass.network.bedrock.util.UnknownBlockDefinitionRegistry;
import org.cloudburstmc.proxypass.ui.ProxyPassWindow;
import org.cloudburstmc.proxypass.ui.Theme;
import tools.jackson.core.Version;
import tools.jackson.core.util.DefaultIndenter;
import tools.jackson.core.util.DefaultPrettyPrinter;
import tools.jackson.core.util.Separators;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.dataformat.yaml.YAMLMapper;

import javax.annotation.Nullable;
import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

@Log4j2
@Getter
public class ProxyPass implements AutoCloseable {

    public static final ObjectMapper JSON_MAPPER;
    public static final YAMLMapper YAML_MAPPER;

    private static final SimpleModule MODULE = new SimpleModule("ProxyPass", Version.unknownVersion())
            .addSerializer(Color.class, new ColorSerializer())
            .addDeserializer(Color.class, new ColorDeserializer())
            .addSerializer(NbtBlockDefinition.class, new NbtDefinitionSerializer())
            .addSerializer(OptionalBoolean.class, new OptionalBooleanSerializer())
            .addSerializer(ByteBuf.class, new ByteBufSerializer());

    private static final DefaultPrettyPrinter PRETTY_PRINTER;

    public static final Map<Integer, String> legacyIdMap = new HashMap<>();

    private static final Duration TRANSFER_WAIT = Duration.ofMinutes(1);

    public static final BedrockCodec CODEC = Bedrock_v2259.CODEC.toBuilder()
            .helper(() -> {
                BedrockCodecHelper helper = Bedrock_v2259.CODEC.createHelper();
                helper.setEncodingSettings(EncodingSettings.UNLIMITED);
                return helper;
            })
            .build();

    static {
        DefaultIndenter indenter = new DefaultIndenter("    ", "\n");
        Separators separators = Separators.createDefaultInstance()
                .withObjectNameValueSpacing(Separators.Spacing.AFTER);

        DefaultPrettyPrinter printer = new DefaultPrettyPrinter().withSeparators(separators);
        printer.indentArraysWith(indenter);
        printer.indentObjectsWith(indenter);

        PRETTY_PRINTER = printer;

        JSON_MAPPER = JsonMapper.builder()
                .addModule(MODULE)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .defaultPrettyPrinter(PRETTY_PRINTER)
                .build();

        YAML_MAPPER = YAMLMapper.builder()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
    }

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean();

    private final NioEventLoopGroup eventLoopGroup = new NioEventLoopGroup();
    @Getter(AccessLevel.NONE)
    private final ExecutorService captureThread = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "ProxyPass capture");
        thread.setDaemon(true);
        return thread;
    });

    private Channel server;
    private final Set<Channel> connections = ConcurrentHashMap.newKeySet();
    private final Set<Channel> clients = ConcurrentHashMap.newKeySet();
    private int maxClients = 0;

    private Configuration configuration;
    private Account currentAccount;
    @Getter(AccessLevel.NONE)
    private final Map<String, Transfer> transfers = new ConcurrentHashMap<>();
    @Setter
    private Consumer<ProxyPlayerSession> sessionInitHandler = (ignored) -> {};

    private Path baseDir;
    private Path sessionsDir;
    private Path dataDir;
    private DefinitionRegistry<BlockDefinition> blockDefinitions;
    private DefinitionRegistry<BlockDefinition> blockDefinitionsHashed;

    static void main(String[] args) throws Exception {
        ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.DISABLED);

        boolean nogui = false;
        for (String arg : args) {
            if (arg.equals("nogui")) {
                nogui = true;
            } else {
                log.warn("Ignoring unknown argument {}: the only one is nogui, for the console", arg);
            }
        }

        if (!nogui && !GraphicsEnvironment.isHeadless()) {
            FlatDarkLaf.setup();
            Theme.install();
            SwingUtilities.invokeLater(ProxyPass::openWindow);
            return;
        }

        if (!nogui) {
            log.info("No display to open the window on, so running in the console");
        }

        Configuration configuration;
        try {
            configuration = Configuration.loadOrCreate(Paths.get(".").resolve("config.yml"));
        } catch (IOException e) {
            log.error(e.getMessage());
            System.exit(1);
            return;
        }

        try (ProxyPass proxy = new ProxyPass()) {
            Runtime.getRuntime().addShutdownHook(new Thread(proxy::shutdown, "ProxyPass shutdown"));
            proxy.boot(configuration, AuthHandler.authenticateCli(configuration, CODEC.getMinecraftVersion()));
            proxy.awaitShutdown();
        }
    }

    private static void openWindow() {
        try {
            new ProxyPassWindow().setVisible(true);
        } catch (UncheckedIOException e) {
            JOptionPane.showMessageDialog(null, e.getCause().getMessage(), "ProxyPass", JOptionPane.ERROR_MESSAGE);
            System.exit(1);
        }
    }

    public void boot(Configuration configuration, @Nullable Account currentAccount) throws IOException {
        if (this.closed.get() || !this.running.compareAndSet(false, true)) {
            throw new IllegalStateException("ProxyPass has already been booted");
        }

        this.configuration = configuration;
        this.currentAccount = currentAccount;

        if (this.currentAccount != null) {
            log.info("Authenticated as {}", this.currentAccount.name());
        } else {
            log.info("Not authenticated");
        }
        log.info("Proxying Minecraft {} (v{})", CODEC.getMinecraftVersion(), CODEC.getProtocolVersion());

        maxClients = configuration.getMaxClients();

        baseDir = Paths.get(".").toAbsolutePath();
        sessionsDir = baseDir.resolve("sessions");
        dataDir = baseDir.resolve("data");
        Files.createDirectories(sessionsDir);
        Files.createDirectories(dataDir);

        if (this.loadGzipNBT("block_palette.nbt") instanceof NbtMap map) {
            List<NbtMap> blocks = map.getList("blocks", NbtType.COMPOUND);
            this.blockDefinitions = new NbtBlockDefinitionRegistry(blocks, false);
            this.blockDefinitionsHashed = new NbtBlockDefinitionRegistry(blocks, true);
        } else {
            this.blockDefinitions = this.blockDefinitionsHashed = new UnknownBlockDefinitionRegistry();
            log.warn("Failed to load block palette. Blocks will appear as runtime IDs in packet traces and creative_content.json!");
        }

        try {
            this.bindListener(this.configuration.getProxy());
        } catch (IOException | RuntimeException e) {
            this.running.set(false);
            throw e;
        }
    }

    private void bindListener(Configuration.Address listener) throws IOException {
        ServerBootstrap bootstrap = new ServerBootstrap().group(this.eventLoopGroup);
        if (this.configuration.getTransport() == Transport.RAKNET) {
            bootstrap.channelFactory(RakChannelFactory.server(NioDatagramChannel.class))
                    .option(RakChannelOption.RAK_ADVERTISEMENT, new BedrockPong()
                            .edition("MCPE")
                            .gameType("Survival")
                            .version(CODEC.getMinecraftVersion())
                            .protocolVersion(CODEC.getProtocolVersion())
                            .motd("ProxyPass")
                            .playerCount(0)
                            .maximumPlayerCount(this.maxClients == 0 ? 20 : this.maxClients)
                            .subMotd("https://github.com/CloudburstMC/ProxyPass")
                            .nintendoLimited(false)
                            .ipv4Port(listener.getPort())
                            .ipv6Port(listener.getPort())
                            .toByteBuf());
        } else {
            try {
                Configuration.NetherNet settings = this.configuration.getNethernet();
                boolean verifyClients = settings.isVerifyClientAuthentication();
                OperatorIdentity identity = OperatorIdentity.fromPemOrCreate(
                        this.baseDir.resolve(settings.getIdentityFile()).toFile(), "ProxyPass");

                NetherNetHTTPServerSignaling.Builder signaling = new NetherNetHTTPServerSignaling.Builder()
                        .setIdentity(identity)
                        .setTokenTrust(verifyClients ? TokenTrust.MINECRAFT_AUTH : TokenTrust.ANY)
                        .setMotd(new PongData.Builder()
                                .setServerName("ProxyPass")
                                .setProtocol(CODEC.getProtocolVersion())
                                .setVersion(CODEC.getMinecraftVersion())
                                .setMaxPlayerCount(this.maxClients == 0 ? 20 : this.maxClients)
                                .setOnlineAuth(verifyClients)
                                .setSelfSignedAuth(!verifyClients)
                                .build());

                if (settings.getTlsCertificate() != null) {
                    signaling.setHttpsPem(this.baseDir.resolve(settings.getTlsCertificate()).toFile(),
                            this.baseDir.resolve(settings.getTlsPrivateKey()).toFile());
                }

                bootstrap.channelFactory(NetherNetChannelFactory.server(signaling.build()))
                        .option(NetherChannelOption.NETHER_SERVER_RTC_HANDSHAKE_TIMEOUT_SECONDS, 30);
            } catch (Exception failure) {
                throw new IOException("Unable to configure the NetherNet listener", failure);
            }
        }

        ProxyChannelInitializer<ProxyServerSession> initializer = new ProxyChannelInitializer<>(this,
                this.configuration.getTransport(), true,
                (peer, id) -> new ProxyServerSession(peer, id, this),
                session -> session.setPacketHandler(new UpstreamPacketHandler(session, this, this.currentAccount))
        );
        bootstrap.childHandler(initializer);

        ChannelFuture bound = bootstrap.bind(listener.getAddress()).awaitUninterruptibly();
        if (!bound.isSuccess()) {
            bound.channel().close();
            throw new IOException("Unable to bind " + listener.getAddress(), bound.cause());
        }

        this.server = bound.channel();
        log.info("{} listener started on {}", this.configuration.getTransport(), listener.getAddress());
    }

    public CompletableFuture<ProxyClientSession> newClient(Configuration.Address destination, KeyPair keyPair, ChainValidationResult.IdentityData identity,
                                                           @Nullable String identityToken,
                                                           Consumer<ProxyClientSession> sessionConsumer) {
        CompletableFuture<ProxyClientSession> result = new CompletableFuture<>();
        log.info("Connecting {} to backend {} using {}", identity.displayName, destination.getAddress(), this.configuration.getTransport());

        Bootstrap bootstrap = new Bootstrap().group(this.eventLoopGroup);
        try {
            if (this.configuration.getTransport() == Transport.RAKNET) {
                bootstrap.channelFactory(RakChannelFactory.client(NioDatagramChannel.class))
                        .option(RakChannelOption.RAK_PROTOCOL_VERSION, CODEC.getRaknetProtocolVersion());
            } else {
                OperatorIdentity assertion = identityToken != null
                        ? OperatorIdentity.fromToken(keyPair, identityToken, issuer(identityToken))
                        : new OperatorIdentity(keyPair.getPrivate(), keyPair.getPublic(), null, "ProxyPass")
                                .forPlayer(identity.xuid, identity.displayName);
                bootstrap.channelFactory(NetherNetChannelFactory.client(
                                () -> new NetherNetHTTPClientSignaling(destination.signalingSettings())))
                        .option(NetherChannelOption.NETHER_CLIENT_IDENTITY, assertion)
                        .option(NetherChannelOption.NETHER_CLIENT_HANDSHAKE_TIMEOUT_MS, 30000);

                if (destination.getServerPublicKey() != null) {
                    TokenTrust pinned = TokenTrust.pinnedTo(EncryptionUtils.parseKey(destination.getServerPublicKey()));
                    bootstrap.option(NetherChannelOption.NETHER_CLIENT_SERVER_TRUST, pinned);
                }
            }

            ProxyChannelInitializer<ProxyClientSession> initializer = new ProxyChannelInitializer<>(this,
                    this.configuration.getTransport(), false,
                    (peer, id) -> new ProxyClientSession(peer, id, this),
                    session -> {
                        sessionConsumer.accept(session);
                        result.complete(session);
                    });
            bootstrap.handler(initializer);

            ChannelFuture connection = bootstrap.connect(destination.getAddress());
            connection.addListener(future -> {
                if (!future.isSuccess()) {
                    result.completeExceptionally(future.cause());
                    connection.channel().close();
                }
            });

            connection.channel().closeFuture().addListener(ignored -> result.completeExceptionally(
                    new IOException("Backend connection closed before login initialization")));
        } catch (Exception failure) {
            result.completeExceptionally(failure);
        }

        return result;
    }

    public void expectTransfer(ChainValidationResult.IdentityData player, Configuration.Address target) {
        this.transfers.put(playerKey(player), new Transfer(target, Instant.now().plus(TRANSFER_WAIT)));
    }

    public Configuration.Address destinationFor(ChainValidationResult.IdentityData player) {
        Transfer transfer = this.transfers.remove(playerKey(player));
        if (transfer == null || Instant.now().isAfter(transfer.expires())) {
            return this.configuration.getDestination();
        }

        log.info("{} rejoined after a transfer, so connecting to {}", player.displayName, transfer.target().getAddress());
        return transfer.target();
    }

    public synchronized boolean registerConnection(Channel channel, boolean incoming) {
        if (!this.running.get() || incoming && this.isFull()) {
            return false;
        }

        this.connections.add(channel);
        if (incoming) {
            this.clients.add(channel);
        }

        channel.closeFuture().addListener(ignored -> {
            this.connections.remove(channel);
            this.clients.remove(channel);
        });

        return true;
    }

    public void refreshOverlays() {
        for (Channel channel : this.clients) {
            ProxyPlayerSession session = channel.attr(ProxyPlayerSession.CAPTURE_SESSION).get();
            if (session != null) {
                session.refreshOverlays();
            }
        }
    }

    public void awaitShutdown() throws InterruptedException {
        synchronized (this) {
            while (this.running.get()) {
                this.wait();
            }
        }
    }

    public void shutdown() {
        synchronized (this) {
            this.running.set(false);
            this.notifyAll();
        }
    }

    @Override
    public void close() {
        this.shutdown();

        if (!this.closed.compareAndSet(false, true)) {
            return;
        }

        if (this.server != null) {
            this.server.close().awaitUninterruptibly();
        }

        List.copyOf(this.connections).forEach(channel -> channel.close().awaitUninterruptibly());
        this.eventLoopGroup.shutdownGracefully().awaitUninterruptibly();

        this.captureThread.shutdown();
        try {
            if (!this.captureThread.awaitTermination(10, TimeUnit.SECONDS)) {
                log.warn("Packet capture did not finish within 10 seconds");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public Executor getCaptureExecutor() {
        return task -> {
            try {
                this.captureThread.execute(task);
            } catch (RejectedExecutionException ignored) {
                // The proxy has closed
            }
        };
    }

    public boolean isHiddenPacket(Class<?> clazz) {
        return this.configuration.getPackets().getHidden().contains(clazz.getSimpleName());
    }

    public boolean isBlockedPacket(Class<?> clazz) {
        return this.configuration.getPackets().getBlocked().contains(clazz.getSimpleName());
    }

    public boolean isFull() {
        return maxClients > 0 && this.clients.size() >= maxClients;
    }

    public void saveCompressedNBT(String dataName, Object dataTag) {
        Path path = dataDir.resolve(dataName + ".nbt");
        try (OutputStream outputStream = newOutputStream(path);
             NBTOutputStream nbtOutputStream = NbtUtils.createGZIPWriter(outputStream)) {
            nbtOutputStream.writeTag(dataTag);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void saveNBT(String dataName, Object dataTag) {
        Path path = dataDir.resolve(dataName + ".nbt");
        try (OutputStream outputStream = newOutputStream(path);
             NBTOutputStream nbtOutputStream = NbtUtils.createNetworkWriter(outputStream)) {
            nbtOutputStream.writeTag(dataTag);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void saveJson(String name, Object object) {
        try (OutputStream outputStream = newOutputStream(dataDir.resolve(name + ".json"))) {
            ProxyPass.JSON_MAPPER.writerWithDefaultPrettyPrinter().writeValue(outputStream, object);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Nullable
    public Object loadGzipNBT(String dataName) {
        Path path = dataDir.resolve(dataName);
        try (InputStream inputStream = Files.newInputStream(path);
             NBTInputStream nbtInputStream = NbtUtils.createGZIPReader(inputStream)) {
            return nbtInputStream.readTag();
        } catch (IOException e) {
            return null;
        }
    }

    private static String issuer(String token) {
        byte[] claims = Base64.getUrlDecoder().decode(token.split("\\.")[1]);
        return JSON_MAPPER.readTree(claims).get("iss").asString();
    }

    private static String playerKey(ChainValidationResult.IdentityData player) {
        boolean noXuid = player.xuid == null || player.xuid.isEmpty();
        return noXuid ? "name:" + player.displayName.toLowerCase(Locale.ROOT) : player.xuid;
    }

    private static OutputStream newOutputStream(Path path) throws IOException {
        return Files.newOutputStream(path, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
    }

    private record Transfer(Configuration.Address target, Instant expires) {
    }
}
