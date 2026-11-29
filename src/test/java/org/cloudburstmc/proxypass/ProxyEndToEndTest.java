package org.cloudburstmc.proxypass;

import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioDatagramChannel;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.netty.channel.raknet.RakChannelFactory;
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption;
import org.cloudburstmc.protocol.bedrock.BedrockClientSession;
import org.cloudburstmc.protocol.bedrock.BedrockPong;
import org.cloudburstmc.protocol.bedrock.BedrockServerSession;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.protocol.bedrock.data.PacketViolationSeverity;
import org.cloudburstmc.protocol.bedrock.data.PacketViolationType;
import org.cloudburstmc.protocol.bedrock.data.debugshape.DebugBox;
import org.cloudburstmc.protocol.bedrock.data.debugshape.DebugShape;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.netty.codec.packet.BedrockPacketCodec;
import org.cloudburstmc.protocol.bedrock.netty.initializer.BedrockClientInitializer;
import org.cloudburstmc.protocol.bedrock.netty.initializer.BedrockServerInitializer;
import org.cloudburstmc.protocol.bedrock.packet.*;
import org.cloudburstmc.protocol.bedrock.util.ChainValidationResult.IdentityData;
import org.cloudburstmc.protocol.bedrock.util.EncryptionUtils;
import org.cloudburstmc.protocol.common.PacketSignal;
import org.cloudburstmc.proxypass.capture.CaptureFile;
import org.cloudburstmc.proxypass.capture.CapturedPacket;
import org.cloudburstmc.proxypass.network.bedrock.util.ForgeryUtils;
import org.jose4j.json.JsonUtil;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwx.HeaderParameterNames;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.crypto.SecretKey;
import java.io.ByteArrayInputStream;
import java.lang.reflect.Constructor;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class ProxyEndToEndTest {

    private static final BedrockCodec CODEC = ProxyPass.CODEC;
    private static final String PLAYER = "EndToEndTester";

    private final NioEventLoopGroup group = new NioEventLoopGroup(2);
    private final List<Channel> channels = new ArrayList<>();

    @AfterEach
    void tearDown() throws Exception {
        this.channels.forEach(channel -> channel.close().awaitUninterruptibly());
        this.group.shutdownGracefully().awaitUninterruptibly();

        try (Stream<Path> dirs = Files.list(Paths.get("sessions"))) {
            for (Path dir : dirs.filter(d -> d.getFileName().toString().startsWith(PLAYER + "-")).toList()) {
                try (Stream<Path> files = Files.walk(dir)) {
                    for (Path path : files.sorted(Comparator.reverseOrder()).toList()) {
                        Files.delete(path);
                    }
                }
            }
        }
    }

    @Test
    void forwardsLogsBlocksAndStripsPacksThroughARealProxy() throws Exception {
        int serverPort = freePort();
        int proxyPort = freePort();
        this.startServer(serverPort, ProxyEndToEndTest::greetAndKick);

        Configuration configuration = Configuration.load(new ByteArrayInputStream("""
                transport: raknet
                proxy: {host: 127.0.0.1, port: %d}
                destination: {host: 127.0.0.1, port: %d}
                account: {online-mode: false}
                packets:
                  log: file
                  ignore-resource-packs: true
                  blocked: [SetTimePacket]
                  hidden: []
                """.formatted(proxyPort, serverPort).getBytes(StandardCharsets.UTF_8))
        );

        Queue<CapturedPacket> uiPackets = new ConcurrentLinkedQueue<>();
        CountDownLatch uiClosed = new CountDownLatch(1);
        ScriptedClient client = new ScriptedClient();
        Path sessionDir;
        try (ProxyPass proxy = new ProxyPass()) {
            Path[] directory = new Path[1];
            proxy.setSessionInitHandler(session -> {
                directory[0] = session.getLogger().getDirectory();
                session.setCaptureListener(uiPackets::add);
                session.setOnClose(uiClosed::countDown);
            });
            proxy.boot(configuration, null);

            this.startClient(proxyPort, client);
            assertTrue(client.disconnected.await(20, TimeUnit.SECONDS),
                    "the client was never disconnected; it received " + names(client.received));
            assertTrue(uiClosed.await(10, TimeUnit.SECONDS), "the session never reported closing");
            sessionDir = directory[0];
        }

        // What the client saw: packs stripped, the blocked packet missing, the kick passed on
        assertEquals(List.of("NetworkSettingsPacket", "ServerToClientHandshakePacket", "PlayStatusPacket",
                "ResourcePacksInfoPacket", "TextPacket", "DisconnectPacket"), names(client.received));
        ResourcePacksInfoPacket packs = find(client.received, ResourcePacksInfoPacket.class);
        assertFalse(packs.isForcedToAccept(), "the client was offered the server's packs");
        assertEquals("hello through the proxy", find(client.received, TextPacket.class).getMessage());
        assertEquals("bye", find(client.received, DisconnectPacket.class).getKickMessage());

        // What was logged: everything after login, the blocked packet marked, the server's packet as sent
        CaptureFile.Capture capture = CaptureFile.read(sessionDir.resolve("packets.jsonl"));
        assertEquals(PLAYER, capture.header().player());
        assertEquals(CODEC.getProtocolVersion(), capture.header().protocolVersion());
        List<String> logged = capture.packets().stream().map(CapturedPacket::name).toList();
        List<String> expected = List.of("PlayStatusPacket", "ResourcePacksInfoPacket", "SetTimePacket",
                "TextPacket", "DisconnectPacket");
        assertTrue(logged.containsAll(expected), logged.toString());
        assertEquals("DisconnectPacket", logged.getLast(), "the last packet is written before the log closes");
        assertTrue(named(capture, "SetTimePacket").blocked());
        boolean forced = ProxyPass.JSON_MAPPER.readTree(named(capture, "ResourcePacksInfoPacket").json())
                .get("forcedToAccept").asBoolean();
        assertTrue(forced, "the log shows the packs as the server sent them");
        assertTrue(Files.exists(sessionDir.resolve("chainData.json")));

        CapturedPacket incomingPacks = named(capture, "ResourcePacksInfoPacket");
        CapturedPacket outgoingPacks = encodedFor(capture, incomingPacks).getFirst();
        assertEquals(PacketRecipient.CLIENT, incomingPacks.observation().recipient());
        assertEquals(PacketRecipient.CLIENT, outgoingPacks.observation().recipient());
        assertEquals(0, outgoingPacks.observation().sender());
        assertEquals(0, outgoingPacks.observation().target());
        assertFalse(ProxyPass.JSON_MAPPER.readTree(outgoingPacks.json()).get("forcedToAccept").asBoolean());
        assertFalse(Arrays.equals(incomingPacks.bytes(), outgoingPacks.bytes()));
        assertArrayEquals(client.frames.get("ResourcePacksInfoPacket"), outgoingPacks.bytes());

        CapturedPacket incomingText = named(capture, "TextPacket");
        CapturedPacket outgoingText = encodedFor(capture, incomingText).getFirst();
        assertEquals("TextPacket", outgoingText.name());
        assertTrue(outgoingText.observation().rawForward());
        assertNull(outgoingText.json());
        assertArrayEquals(incomingText.bytes(), outgoingText.bytes());
        assertArrayEquals(client.frames.get("TextPacket"), outgoingText.bytes());
        assertTrue(encodedFor(capture, named(capture, "SetTimePacket")).isEmpty());
        assertTrue(encodedFor(capture, named(capture, "DisconnectPacket")).stream()
                .anyMatch(packet -> Arrays.equals(client.frames.get("DisconnectPacket"), packet.bytes())));
        assertFalse(logged.contains("LoginPacket"), "authentication data stays out of the capture");

        // The UI saw what the log saw
        assertEquals(logged, uiPackets.stream().map(CapturedPacket::name).toList());
    }

    @Test
    void followsAServerTransferThroughTheProxy() throws Exception {
        int lobbyPort = freePort();
        int gamePort = freePort();
        int proxyPort = freePort();
        CountDownLatch arrived = new CountDownLatch(1);
        this.startServer(lobbyPort, session -> transfer(session, gamePort));
        this.startServer(gamePort, session -> {
            arrived.countDown();
            session.disconnect("welcome to the game");
        });

        Configuration configuration = Configuration.load(new ByteArrayInputStream("""
                transport: raknet
                proxy: {host: 127.0.0.1, port: %d}
                destination: {host: 127.0.0.1, port: %d}
                account: {online-mode: false}
                packets: {log: off}
                """.formatted(proxyPort, lobbyPort).getBytes(StandardCharsets.UTF_8)));

        try (ProxyPass proxy = new ProxyPass()) {
            proxy.boot(configuration, null);

            ScriptedClient lobby = new ScriptedClient();
            this.startClient(proxyPort, lobby);
            assertTrue(lobby.transferred.await(20, TimeUnit.SECONDS),
                    "the client was never transferred; it received " + names(lobby.received));

            TransferPacket transfer = find(lobby.received, TransferPacket.class);
            assertEquals("127.0.0.1", transfer.getAddress());
            int port = transfer.getPort();
            assertEquals(proxyPort, port);

            ScriptedClient game = new ScriptedClient();
            this.startClient(port, game);
            assertTrue(arrived.await(20, TimeUnit.SECONDS), "the player never reached the game server");
            assertTrue(game.disconnected.await(20, TimeUnit.SECONDS));
            assertEquals("welcome to the game", find(game.received, DisconnectPacket.class).getKickMessage());
        }
    }

    @Test
    void turnsOffTheClientCacheAndPassesViolationsOn() throws Exception {
        int serverPort = freePort();
        int proxyPort = freePort();
        CountDownLatch loggedIn = new CountDownLatch(1);
        Queue<BedrockPacket> atServer = new ConcurrentLinkedQueue<>();
        CountDownLatch bothArrived = new CountDownLatch(2);
        Queue<CapturedPacket> observed = new ConcurrentLinkedQueue<>();
        CountDownLatch bothEncoded = new CountDownLatch(2);
        this.startServer(serverPort, session -> loggedIn.countDown(), packet -> {
            if (packet instanceof ClientCacheStatusPacket || packet instanceof PacketViolationWarningPacket) {
                atServer.add(packet);
                bothArrived.countDown();
            }
        });

        Configuration configuration = Configuration.load(new ByteArrayInputStream("""
                transport: raknet
                proxy: {host: 127.0.0.1, port: %d}
                destination: {host: 127.0.0.1, port: %d}
                account: {online-mode: false}
                packets: {log: off, client-cache: false}
                """.formatted(proxyPort, serverPort).getBytes(StandardCharsets.UTF_8)));

        try (ProxyPass proxy = new ProxyPass()) {
            proxy.setSessionInitHandler(session -> session.setCaptureListener(packet -> {
                observed.add(packet);
                boolean tracked = packet.name().equals("ClientCacheStatusPacket")
                        || packet.name().equals("PacketViolationWarningPacket");
                if (packet.direction() == CapturedPacket.Direction.SERVER_BOUND
                        && packet.observation().stage() == CapturedPacket.Stage.ENCODED
                        && tracked) {
                    bothEncoded.countDown();
                }
            }));
            proxy.boot(configuration, null);

            ScriptedClient client = new ScriptedClient();
            this.startClient(proxyPort, client);
            assertTrue(loggedIn.await(20, TimeUnit.SECONDS), "the player never logged in");

            ClientCacheStatusPacket cache = new ClientCacheStatusPacket();
            cache.setSupported(true);
            client.send(cache);

            PacketViolationWarningPacket violation = new PacketViolationWarningPacket();
            violation.setType(PacketViolationType.MALFORMED_PACKET);
            violation.setSeverity(PacketViolationSeverity.WARNING);
            violation.setPacketCauseId(9);
            violation.setContext("could not read the message");
            client.send(violation);

            assertTrue(bothArrived.await(20, TimeUnit.SECONDS), "the server received " + names(atServer));
            assertTrue(bothEncoded.await(10, TimeUnit.SECONDS), "server-bound writes were not captured");
            assertFalse(find(atServer, ClientCacheStatusPacket.class).isSupported(), "the cache is off");
            assertEquals(9, find(atServer, PacketViolationWarningPacket.class).getPacketCauseId());
            List<CapturedPacket> cacheFrames = observed.stream()
                    .filter(packet -> packet.name().equals("ClientCacheStatusPacket"))
                    .toList();
            assertEquals(2, cacheFrames.size());
            CapturedPacket received = cacheFrames.getFirst();
            CapturedPacket encoded = cacheFrames.getLast();
            assertEquals(CapturedPacket.Stage.RECEIVED, received.observation().stage());
            assertEquals(CapturedPacket.Stage.ENCODED, encoded.observation().stage());
            assertEquals(CapturedPacket.Direction.SERVER_BOUND, encoded.direction());
            assertEquals(received.observation().correlation(), encoded.observation().correlation());
            assertFalse(Arrays.equals(received.bytes(), encoded.bytes()));
        }
    }

    @Test
    void appliesChunkBordersToExistingAndNewSessions() throws Exception {
        int serverPort = freePort();
        int proxyPort = freePort();
        this.startServer(serverPort, session -> {
            ChangeDimensionPacket dimension = new ChangeDimensionPacket();
            dimension.setDimension(0);
            dimension.setPosition(Vector3f.from(-1, 20, 0));
            session.sendPacket(dimension);
        });

        Configuration configuration = Configuration.load(new ByteArrayInputStream("""
                transport: raknet
                proxy: {host: 127.0.0.1, port: %d}
                destination: {host: 127.0.0.1, port: %d}
                account: {online-mode: false}
                packets: {log: off}
                """.formatted(proxyPort, serverPort).getBytes(StandardCharsets.UTF_8)));

        try (ProxyPass proxy = new ProxyPass()) {
            LinkedBlockingQueue<CapturedPacket> capture = new LinkedBlockingQueue<>();
            proxy.setSessionInitHandler(session -> session.setCaptureListener(packet -> {
                if (packet.name().equals("DebugDrawerPacket")) {
                    capture.add(packet);
                }
            }));
            proxy.boot(configuration, null);

            ScriptedClient client = new ScriptedClient();
            this.startClient(proxyPort, client);
            assertTrue(client.dimensionChanged.await(10, TimeUnit.SECONDS));
            client.send(new SetLocalPlayerAsInitializedPacket());
            assertNull(client.debugShapes.poll(250, TimeUnit.MILLISECONDS), "the overlay starts off");
            configuration.getPackets().setChunkBorders(true);
            proxy.refreshChunkBorders();

            DebugDrawerPacket drawn = client.debugShapes.poll(10, TimeUnit.SECONDS);
            assertNotNull(drawn, "the client received no chunk borders");
            assertEquals(2, drawn.getShapes().size());
            DebugBox column = assertInstanceOf(DebugBox.class, drawn.getShapes().getFirst());
            assertEquals(Vector3f.from(-8, 128, 8), column.getPosition());

            CapturedPacket encoded = capture.poll(10, TimeUnit.SECONDS);
            assertNotNull(encoded, "the generated packet was not captured");
            assertEquals(CapturedPacket.Direction.CLIENT_BOUND, encoded.direction());
            assertEquals(CapturedPacket.Stage.ENCODED, encoded.observation().stage());
            assertEquals(0, encoded.observation().correlation());

            ScriptedClient joinedLater = new ScriptedClient();
            this.startClient(proxyPort, joinedLater);
            assertTrue(joinedLater.dimensionChanged.await(10, TimeUnit.SECONDS));
            joinedLater.send(new SetLocalPlayerAsInitializedPacket());
            DebugDrawerPacket laterDrawn = joinedLater.debugShapes.poll(10, TimeUnit.SECONDS);
            assertNotNull(laterDrawn, "the new session did not inherit the setting");
            assertEquals(2, laterDrawn.getShapes().size());

            configuration.getPackets().setChunkBorders(false);
            proxy.refreshChunkBorders();
            assertBordersCleared(client, drawn);
            assertBordersCleared(joinedLater, laterDrawn);
        }
    }

    private static void assertBordersCleared(ScriptedClient client, DebugDrawerPacket drawn) throws InterruptedException {
        DebugDrawerPacket cleared = client.debugShapes.poll(10, TimeUnit.SECONDS);
        assertNotNull(cleared, "the client received no removal packet");
        assertEquals(drawn.getShapes().stream().map(DebugShape::getId).toList(),
                cleared.getShapes().stream().map(DebugShape::getId).toList());
        assertTrue(cleared.getShapes().stream().allMatch(shape -> shape.getType() == null));
    }

    private void startServer(int port, Consumer<BedrockServerSession> onLogin) {
        this.startServer(port, onLogin, packet -> {});
    }

    private void startServer(int port, Consumer<BedrockServerSession> onLogin, Consumer<BedrockPacket> onPacket) {
        ByteBuf pong = new BedrockPong()
                .edition("MCPE")
                .motd("Test")
                .subMotd("Test")
                .playerCount(0)
                .maximumPlayerCount(1)
                .gameType("Survival")
                .protocolVersion(CODEC.getProtocolVersion())
                .version(CODEC.getMinecraftVersion())
                .ipv4Port(port)
                .ipv6Port(port)
                .toByteBuf();

        Channel channel = new ServerBootstrap()
                .channelFactory(RakChannelFactory.server(NioDatagramChannel.class))
                .group(this.group)
                .option(RakChannelOption.RAK_ADVERTISEMENT, pong)
                .childHandler(new BedrockServerInitializer() {
                    @Override
                    protected void initSession(BedrockServerSession session) {
                        session.setCodec(CODEC);
                        session.setPacketHandler(new ScriptedServer(session, onLogin, onPacket));
                    }
                })
                .bind(new InetSocketAddress("127.0.0.1", port))
                .syncUninterruptibly()
                .channel();

        this.channels.add(channel);
    }

    private void startClient(int proxyPort, ScriptedClient client) {
        Channel channel = new Bootstrap()
                .channelFactory(RakChannelFactory.client(NioDatagramChannel.class))
                .group(this.group)
                .option(RakChannelOption.RAK_PROTOCOL_VERSION, CODEC.getRaknetProtocolVersion())
                .handler(new BedrockClientInitializer() {
                    @Override
                    protected void initSession(BedrockClientSession session) {
                        session.setCodec(CODEC);
                        client.start(session);
                    }
                })
                .connect(new InetSocketAddress("127.0.0.1", proxyPort))
                .syncUninterruptibly()
                .channel();

        this.channels.add(channel);
    }

    private static int freePort() throws Exception {
        try (DatagramSocket socket = new DatagramSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static List<String> names(Collection<?> packets) {
        return packets.stream().map(packet -> packet.getClass().getSimpleName()).toList();
    }

    private static <T> T find(Collection<?> packets, Class<T> type) {
        return packets.stream().filter(type::isInstance).map(type::cast).findFirst().orElseThrow();
    }

    private static CapturedPacket named(CaptureFile.Capture capture, String name) {
        return capture.packets().stream().filter(packet -> packet.name().equals(name)).findFirst().orElseThrow();
    }

    private static List<CapturedPacket> encodedFor(CaptureFile.Capture capture, CapturedPacket received) {
        assertEquals(CapturedPacket.Stage.RECEIVED, received.observation().stage());
        return capture.packets().stream()
                .filter(packet -> packet.observation().stage() == CapturedPacket.Stage.ENCODED
                        && packet.observation().correlation() == received.observation().correlation())
                .toList();
    }

    @SuppressWarnings("resource") // The channel's event loop is shared, not ours to close
    private static void greetAndKick(BedrockServerSession session) {
        PlayStatusPacket status = new PlayStatusPacket();
        status.setStatus(PlayStatusPacket.Status.LOGIN_SUCCESS);
        session.sendPacket(status);

        ResourcePacksInfoPacket packs = new ResourcePacksInfoPacket();
        packs.setForcedToAccept(true);
        packs.setWorldTemplateId(new UUID(0, 0));
        packs.setWorldTemplateVersion("");
        session.sendPacket(packs);

        SetTimePacket time = new SetTimePacket();
        time.setTime(6000);
        session.sendPacket(time);

        TextPacket text = new TextPacket();
        text.setType(TextPacket.Type.RAW);
        text.setMessage("hello through the proxy");
        text.setSourceName("");
        text.setXuid("");
        text.setPlatformChatId("");
        text.setFilteredMessage("");
        session.sendPacket(text);

        session.getPeer().getChannel().eventLoop().schedule(() -> session.disconnect("bye"), 300, TimeUnit.MILLISECONDS);
    }

    private static void transfer(BedrockServerSession session, int port) {
        PlayStatusPacket status = new PlayStatusPacket();
        status.setStatus(PlayStatusPacket.Status.LOGIN_SUCCESS);
        session.sendPacket(status);

        TransferPacket transfer = new TransferPacket();
        transfer.setAddress("127.0.0.1");
        transfer.setPort(port);
        session.sendPacket(transfer);
    }

    private record ScriptedServer(BedrockServerSession session, Consumer<BedrockServerSession> onLogin,
                                  Consumer<BedrockPacket> onPacket) implements BedrockPacketHandler {

        @Override
        public PacketSignal handlePacket(BedrockPacket packet) {
            this.onPacket.accept(packet);
            return BedrockPacketHandler.super.handlePacket(packet);
        }

        @Override
        public PacketSignal handle(RequestNetworkSettingsPacket packet) {
            NetworkSettingsPacket settings = new NetworkSettingsPacket();
            settings.setCompressionAlgorithm(PacketCompressionAlgorithm.ZLIB);
            settings.setCompressionThreshold(0);
            this.session.sendPacketImmediately(settings);
            this.session.setCompression(PacketCompressionAlgorithm.ZLIB);

            return PacketSignal.HANDLED;
        }

        @Override
        public PacketSignal handle(LoginPacket packet) {
            this.onLogin.accept(this.session);
            return PacketSignal.HANDLED;
        }
    }

    private static final class ScriptedClient implements BedrockPacketHandler {

        final Queue<BedrockPacket> received = new ConcurrentLinkedQueue<>();
        final Map<String, byte[]> frames = new ConcurrentHashMap<>();
        final CountDownLatch disconnected = new CountDownLatch(1);
        final CountDownLatch transferred = new CountDownLatch(1);
        final CountDownLatch dimensionChanged = new CountDownLatch(1);
        final LinkedBlockingQueue<DebugDrawerPacket> debugShapes = new LinkedBlockingQueue<>();

        private final KeyPair key = EncryptionUtils.createKeyPair();
        private BedrockClientSession session;

        void send(BedrockPacket packet) {
            this.session.sendPacketImmediately(packet);
        }

        void start(BedrockClientSession session) {
            this.session = session;
            session.setPacketHandler(this);
            session.getPeer().getChannel().pipeline().addAfter(BedrockPacketCodec.NAME, "test-frame-capture",
                    new ChannelInboundHandlerAdapter() {
                        @Override
                        public void channelRead(ChannelHandlerContext context, Object message) {
                            if (message instanceof BedrockPacketWrapper wrapper) {
                                frames.put(wrapper.getPacket().getClass().getSimpleName(),
                                        ByteBufUtil.getBytes(wrapper.getPacketBuffer()));
                            }
                            context.fireChannelRead(message);
                        }
                    });

            RequestNetworkSettingsPacket request = new RequestNetworkSettingsPacket();
            request.setProtocolVersion(CODEC.getProtocolVersion());
            session.sendPacketImmediately(request);
        }

        @Override
        public PacketSignal handlePacket(BedrockPacket packet) {
            this.received.add(packet);
            return BedrockPacketHandler.super.handlePacket(packet);
        }

        @Override
        public PacketSignal handle(NetworkSettingsPacket packet) {
            this.session.setCompression(packet.getCompressionAlgorithm());

            Map<String, String> skin = Map.of("SkinId", "test", "ServerAddress", "127.0.0.1");
            LoginPacket login = new LoginPacket();
            login.setProtocolVersion(CODEC.getProtocolVersion());
            login.setAuthPayload(ForgeryUtils.forgeOfflineAuth(this.key, identity()));
            login.setClientJwt(ForgeryUtils.forgeSkinData(this.key, skin));
            this.session.sendPacketImmediately(login);

            return PacketSignal.HANDLED;
        }

        @Override
        public PacketSignal handle(ServerToClientHandshakePacket packet) {
            try {
                JsonWebSignature jws = new JsonWebSignature();
                jws.setCompactSerialization(packet.getJwt());
                ECPublicKey server = EncryptionUtils.parseKey(jws.getHeader(HeaderParameterNames.X509_URL));

                String salt = (String) JsonUtil.parseJson(jws.getUnverifiedPayload()).get("salt");
                byte[] saltBytes = Base64.getDecoder().decode(salt);
                SecretKey secret = EncryptionUtils.getSecretKey(this.key.getPrivate(), server, saltBytes);

                this.session.enableEncryption(secret);
                this.session.sendPacketImmediately(new ClientToServerHandshakePacket());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }

            return PacketSignal.HANDLED;
        }

        @Override
        public PacketSignal handle(TransferPacket packet) {
            this.transferred.countDown();
            return PacketSignal.HANDLED;
        }

        @Override
        public PacketSignal handle(ChangeDimensionPacket packet) {
            this.dimensionChanged.countDown();
            return PacketSignal.HANDLED;
        }

        @Override
        public PacketSignal handle(DebugDrawerPacket packet) {
            this.debugShapes.add(packet);
            return PacketSignal.HANDLED;
        }

        @Override
        public PacketSignal handle(DisconnectPacket packet) {
            this.disconnected.countDown();
            return PacketSignal.HANDLED;
        }

        @Override
        public void onDisconnect(CharSequence reason) {
            this.disconnected.countDown();
        }

        private static IdentityData identity() {
            try {
                Constructor<IdentityData> constructor = IdentityData.class.getDeclaredConstructor(
                        String.class, UUID.class, String.class, String.class, String.class);
                constructor.setAccessible(true);
                return constructor.newInstance(PLAYER, UUID.randomUUID(), "1234567890", null, null);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
