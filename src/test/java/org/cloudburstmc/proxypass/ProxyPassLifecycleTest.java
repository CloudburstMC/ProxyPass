package org.cloudburstmc.proxypass;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.net.DatagramSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ProxyPassLifecycleTest {

    @Test
    void bootReturnsAndTheProxyRunsUntilShutdown() throws Exception {
        try (ProxyPass proxy = new ProxyPass()) {
            proxy.boot(raknetOnFreePort(), null);
            assertTrue(proxy.getRunning().get());
            assertTrue(proxy.getServer().isActive());

            CountDownLatch stopped = new CountDownLatch(1);
            Thread waiter = new Thread(() -> {
                try {
                    proxy.awaitShutdown();
                    stopped.countDown();
                } catch (InterruptedException ignored) {
                    // Nothing interrupts it
                }
            });
            waiter.start();

            assertFalse(stopped.await(300, TimeUnit.MILLISECONDS), "awaitShutdown returned while running");
            proxy.shutdown();
            assertTrue(stopped.await(5, TimeUnit.SECONDS), "awaitShutdown did not return after shutdown");
        }
    }

    @Test
    void closeReleasesThePortForTheNextProxy() throws Exception {
        Configuration configuration = raknetOnFreePort();

        ProxyPass first = new ProxyPass();
        first.boot(configuration, null);
        first.close();
        assertFalse(first.getServer().isActive());

        try (ProxyPass second = new ProxyPass()) {
            second.boot(configuration, null);
            assertTrue(second.getServer().isActive());
        }
    }

    @Test
    void bootsOnlyOnce() throws Exception {
        Configuration configuration = raknetOnFreePort();

        try (ProxyPass proxy = new ProxyPass()) {
            proxy.boot(configuration, null);
            assertThrows(IllegalStateException.class, () -> proxy.boot(configuration, null));
        }

        ProxyPass closed = new ProxyPass();
        closed.close();
        assertThrows(IllegalStateException.class, () -> closed.boot(configuration, null));
    }

    private static Configuration raknetOnFreePort() throws Exception {
        int port;
        try (DatagramSocket socket = new DatagramSocket(0)) {
            port = socket.getLocalPort();
        }

        return Configuration.load(new ByteArrayInputStream("""
                transport: raknet
                proxy: {host: 127.0.0.1, port: %d}
                destination: {host: 127.0.0.1, port: 19132}
                account: {online-mode: false}
                """.formatted(port).getBytes(StandardCharsets.UTF_8))
        );
    }
}
