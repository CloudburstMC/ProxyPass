package org.cloudburstmc.proxypass.ui;

import com.formdev.flatlaf.FlatClientProperties;
import lombok.extern.log4j.Log4j2;
import org.cloudburstmc.proxypass.Configuration;
import org.cloudburstmc.proxypass.ProxyPass;
import org.cloudburstmc.proxypass.auth.Account;
import org.cloudburstmc.proxypass.auth.AccountIdentity;
import org.cloudburstmc.proxypass.auth.AuthHandler;
import org.cloudburstmc.proxypass.network.Transport;
import org.cloudburstmc.proxypass.network.bedrock.session.ProxyPlayerSession;
import org.cloudburstmc.proxypass.ui.components.*;

import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * The ProxyPass window: the connection bar, the sessions, the log and what the proxy does with packets.
 */
@Log4j2
public class ProxyPassWindow extends JFrame {

    private static final Path CONFIG = Paths.get(".").resolve("config.yml");

    private final Configuration configuration;
    private final SessionsPanel sessions = new SessionsPanel(Paths.get(".").resolve("sessions").toFile(), this::updateSessionCount);
    private final JTabbedPane tabs = new JTabbedPane();
    private final JLabel status = new JLabel();
    private final JLabel sessionCount = new JLabel();

    private volatile ProxyPass proxy;

    public ProxyPassWindow() {
        try {
            this.configuration = Configuration.loadOrCreate(CONFIG);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to load config.yml", e);
        }

        this.setTitle("ProxyPass");
        this.setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        this.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                ProxyPassWindow.this.stop();
                System.exit(0);
            }
        });

        this.setLayout(new BorderLayout());
        this.add(this.connectionBar(), BorderLayout.NORTH);
        this.add(this.fillTabs(), BorderLayout.CENTER);
        this.add(this.statusBar(), BorderLayout.SOUTH);
        this.setStatus("Stopped", null);

        this.setMinimumSize(new Dimension(960, 600));
        this.setSize(1400, 860);
        this.setLocationRelativeTo(null);
    }

    private ConnectionBar connectionBar() {
        ConnectionBar.Listener listener = new ConnectionBar.Listener() {
            @Override
            public void start(ConnectionBar.Settings settings) throws Exception {
                ProxyPassWindow.this.start(settings);
            }

            @Override
            public void stop() {
                ProxyPassWindow.this.stop();
            }
        };

        String gameVersion = ProxyPass.CODEC.getMinecraftVersion();
        return new ConnectionBar(this.configuration, gameVersion, listener);
    }

    private JTabbedPane fillTabs() {
        this.tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_TYPE, FlatClientProperties.TABBED_PANE_TAB_TYPE_UNDERLINED);
        this.tabs.addTab("Sessions", this.sessions);
        this.tabs.addTab("Log", new LogComponent());
        PacketSettingsComponent packets = new PacketSettingsComponent(this.configuration.getPackets(), this::applyPacketSettings);
        this.tabs.addTab("Packets", packets);
        return this.tabs;
    }

    private JComponent statusBar() {
        this.sessionCount.setForeground(Theme.muted());

        JPanel bar = new JPanel(new BorderLayout());
        bar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, UIManager.getColor("Component.borderColor")),
                BorderFactory.createEmptyBorder(4, 10, 4, 10))
        );
        bar.add(this.status, BorderLayout.CENTER);
        bar.add(this.sessionCount, BorderLayout.EAST);
        return bar;
    }

    private void start(ConnectionBar.Settings start) throws Exception {
        this.setStatus("Starting…", null);
        this.remember(start);

        Account account = null;
        try {
            if (start.account() != null) {
                account = AuthHandler.fromJson(start.account(), ProxyPass.CODEC.getMinecraftVersion());
                account.refreshIfExpired();
                if (this.configuration.getAccount().isRemember()) {
                    AuthHandler.saveAccount(account);
                }
            }

            ProxyPass proxy = new ProxyPass();
            proxy.setSessionInitHandler(this::onSession);
            try {
                proxy.boot(this.configuration, account);
            } catch (Exception e) {
                proxy.close();
                throw e;
            }

            this.proxy = proxy;
            proxy.refreshChunkBorders();
        } catch (Exception e) {
            this.setStatus("Stopped", null);
            throw e;
        }

        String join = start.proxy().getHost().equals("0.0.0.0") ? "this computer's address" : start.proxy().getHost();
        this.setStatus("Listening on %s:%d, forwarding to %s:%d  ·  %s %s  ·  %s".formatted(
                start.proxy().getHost(), start.proxy().getPort(),
                start.target().getHost(), start.target().getPort(),
                start.transport() == Transport.NETHERNET ? "NetherNet" : "RakNet",
                ProxyPass.CODEC.getMinecraftVersion(),
                account == null ? "offline" : "as " + account.name()), Theme.connected());
        SwingUtilities.invokeLater(() -> this.sessions.setEmptyText(
                "Join <b>%s</b> on port <b>%d</b> from Minecraft %s."
                        .formatted(join, start.proxy().getPort(), ProxyPass.CODEC.getMinecraftVersion())));
    }

    private void stop() {
        ProxyPass proxy = this.proxy;
        this.proxy = null;
        if (proxy != null) {
            proxy.close();
        }

        this.setStatus("Stopped", null);
        SwingUtilities.invokeLater(() -> this.sessions.setEmptyText("Start the proxy, then join it from Minecraft."));
    }

    /**
     * Called on the session's event loop, before any packet passes.
     */
    private void onSession(ProxyPlayerSession session) {
        SessionView[] view = new SessionView[1];
        SwingUtilities.invokeLater(() -> {
            view[0] = this.sessions.add(session.getHeader(), null);
            view[0].setOnClosed(() -> session.setCaptureListener(null));
        });
        session.setCaptureListener(packet -> SwingUtilities.invokeLater(() -> view[0].add(packet)));
        session.setOnClose(() -> SwingUtilities.invokeLater(() -> {
            view[0].markDisconnected();
            this.updateSessionCount();
        }));
    }

    /**
     * Puts what the proxy is started with into the configuration, and saves it.
     */
    private void remember(ConnectionBar.Settings start) {
        this.configuration.setTransport(start.transport());
        this.configuration.setProxy(start.proxy());
        this.configuration.setDestination(start.target());

        Configuration.AccountSettings account = this.configuration.getAccount();
        String xuid = start.account() == null ? null : AccountIdentity.of(start.account()).xuid();
        account.setOnlineMode(start.account() != null);
        account.setDefaultName(xuid == null ? "" : xuid);

        this.saveSettings();
    }

    private void applyPacketSettings() {
        ProxyPass proxy = this.proxy;
        if (proxy != null) {
            proxy.refreshChunkBorders();
        }
        this.saveSettings();
    }

    private void saveSettings() {
        try {
            this.configuration.save(CONFIG);
        } catch (IOException e) {
            log.warn("Unable to save {}", CONFIG, e);
        }
    }

    private void setStatus(String text, Color dot) {
        Runnable update = () -> {
            this.status.setText(dot == null ? text : "<html><span style='color:%s'>●</span>&nbsp; %s</html>".formatted(Theme.hex(dot), text));
            this.updateSessionCount();
        };

        if (SwingUtilities.isEventDispatchThread()) {
            update.run();
        } else {
            SwingUtilities.invokeLater(update);
        }
    }

    private void updateSessionCount() {
        int live = this.sessions.liveCount();
        this.sessionCount.setText(switch (live) {
            case 0 -> "No players connected";
            case 1 -> "1 player connected";
            default -> live + " players connected";
        });
    }
}
