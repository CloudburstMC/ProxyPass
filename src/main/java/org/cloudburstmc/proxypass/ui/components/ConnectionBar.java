package org.cloudburstmc.proxypass.ui.components;

import com.formdev.flatlaf.FlatClientProperties;
import com.google.gson.JsonObject;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import lombok.extern.log4j.Log4j2;
import net.raphimc.minecraftauth.msa.model.MsaDeviceCode;
import org.cloudburstmc.proxypass.Configuration;
import org.cloudburstmc.proxypass.auth.Account;
import org.cloudburstmc.proxypass.auth.AccountIdentity;
import org.cloudburstmc.proxypass.auth.AuthHandler;
import org.cloudburstmc.proxypass.auth.GamerpicCache;
import org.cloudburstmc.proxypass.network.Transport;
import org.cloudburstmc.proxypass.ui.Theme;
import org.cloudburstmc.proxypass.ui.components.swing.JAddressField;

import javax.annotation.Nullable;
import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URI;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;

/**
 * The bar to choose an account, transport and addresses, and to start and stop the proxy.
 */
@Log4j2
public class ConnectionBar extends JPanel {

    private static final String START_STYLE = "font: bold; foreground: #FFFFFF; background: #2E7D32; borderColor: #2E7D32; focusedBorderColor: #43A047";
    private static final String STOP_STYLE = "font: bold; foreground: #FFFFFF; background: #B3261E; borderColor: #B3261E; focusedBorderColor: #D9534F";

    private static final ExecutorService BACKGROUND = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "ProxyPass UI worker");
        thread.setDaemon(true);
        return thread;
    });

    private final Listener listener;
    private final String gameVersion;
    private final Configuration.AccountSettings accountSettings;
    private final JComboBox<UIAccount> accounts = new JComboBox<>();
    private final JButton addAccount = new JButton("Sign in…");
    private final JComboBox<Transport> transports = new JComboBox<>(Transport.values());
    private final JAddressField proxy;
    private final JAddressField target;
    private final JButton startStop = new JButton("Start");

    private boolean running;

    /**
     * @param gameVersion The game version the proxy speaks, which accounts sign in for
     */
    public ConnectionBar(Configuration configuration, String gameVersion, Listener listener) {
        super(new GridBagLayout());
        this.listener = listener;
        this.gameVersion = gameVersion;
        this.accountSettings = configuration.getAccount();

        this.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, UIManager.getColor("Component.borderColor")),
                BorderFactory.createEmptyBorder(8, 10, 10, 10))
        );

        this.fillAccounts(configuration.getAccount());
        this.fillTransports(configuration.getTransport());

        this.proxy = new JAddressField(configuration.getProxy().getHost(), configuration.getProxy().getPort());
        this.proxy.setToolTipText("Where Minecraft connects to the proxy");

        Configuration.Address destination = configuration.getDestination();
        this.target = new JAddressField(destination.getHost(), destination.getPort());
        this.target.setToolTipText("The server the proxy connects to");

        this.startStop.putClientProperty(FlatClientProperties.STYLE, START_STYLE);
        this.startStop.setPreferredSize(new Dimension(96, this.startStop.getPreferredSize().height + 4));
        this.startStop.addActionListener(ignored -> this.toggle(configuration));

        JPanel accountPanel = new JPanel(new BorderLayout(4, 0));
        accountPanel.add(this.accounts, BorderLayout.CENTER);
        accountPanel.add(this.addAccount, BorderLayout.EAST);

        this.addField(0, "Account", accountPanel, 0.25);
        this.addField(1, "Transport", this.transports, 0);
        this.addField(2, "Listen on", this.proxy, 0.25);
        this.addField(3, "Server", this.target, 0.5);

        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 4;
        c.gridy = 1;
        c.anchor = GridBagConstraints.SOUTH;
        c.insets = new Insets(0, 8, 0, 0);
        this.add(this.startStop, c);
    }

    private void fillAccounts(Configuration.AccountSettings settings) {
        this.accounts.setRenderer(new AccountRenderer());
        this.accounts.addItem(new UIAccount(null));

        UIAccount chosen = null;
        String name = settings.getDefaultName().trim();
        for (JsonObject saved : AuthHandler.readAccounts()) {
            UIAccount entry = new UIAccount(saved);
            this.accounts.addItem(entry);

            boolean named = name.isEmpty() ? chosen == null : entry.identity.matches(name);
            if (settings.isOnlineMode() && named) {
                chosen = entry;
            }
        }

        if (chosen != null) {
            this.accounts.setSelectedItem(chosen);
        }

        this.accounts.setToolTipText("The account the proxy joins the server as. Offline joins as the connecting player, unauthenticated");
        this.addAccount.addActionListener(ignored -> this.signIn());
    }

    private void fillTransports(Transport selected) {
        this.transports.setSelectedItem(selected);
        this.transports.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean selected, boolean focused) {
                String name = value == Transport.NETHERNET ? "NetherNet" : "RakNet";
                return super.getListCellRendererComponent(list, name, index, selected, focused);
            }
        });
        this.transports.setToolTipText("NetherNet for 1.26.60 servers and later that serve it, RakNet otherwise");
    }

    private void addField(int column, String caption, JComponent field, double weight) {
        JLabel label = new JLabel(caption);
        label.setForeground(Theme.muted());
        label.putClientProperty(FlatClientProperties.STYLE_CLASS, "small");
        label.setLabelFor(field);

        GridBagConstraints c = new GridBagConstraints();
        c.gridx = column;
        c.gridy = 0;
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(0, column == 0 ? 0 : 8, 3, 0);
        this.add(label, c);

        c.gridy = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.weightx = weight;
        c.insets = new Insets(0, column == 0 ? 0 : 8, 0, 0);
        this.add(field, c);
    }

    private void toggle(Configuration configuration) {
        this.startStop.setEnabled(false);

        if (this.running) {
            this.startStop.setText("Stopping…");
            BACKGROUND.execute(() -> {
                this.listener.stop();
                SwingUtilities.invokeLater(() -> this.setRunning(false));
            });
            return;
        }

        this.startStop.setText("Starting…");
        this.setInputsEnabled(false);
        Settings settings = new Settings(
                selected(this.transports),
                configuration.getProxy().withEndpoint(this.proxy.getHost(), this.proxy.getPort()),
                configuration.getDestination().withEndpoint(this.target.getHost(), this.target.getPort()),
                selected(this.accounts).json()
        );

        BACKGROUND.execute(() -> {
            try {
                this.listener.start(settings);
                SwingUtilities.invokeLater(() -> this.setRunning(true));
            } catch (Exception e) {
                log.error("Unable to start the proxy", e);
                SwingUtilities.invokeLater(() -> {
                    this.setRunning(false);
                    JOptionPane.showMessageDialog(this, "Unable to start the proxy:\n" + e.getMessage(), "ProxyPass", JOptionPane.ERROR_MESSAGE);
                });
            }
        });
    }

    /**
     * The choice in a list that always has one, as each of the bar's lists does.
     */
    private static <T> T selected(JComboBox<T> box) {
        return Objects.requireNonNull(box.getItemAt(box.getSelectedIndex()), "The list has no choice");
    }

    private void setRunning(boolean running) {
        this.running = running;
        this.startStop.setText(running ? "Stop" : "Start");
        this.startStop.putClientProperty(FlatClientProperties.STYLE, running ? STOP_STYLE : START_STYLE);
        this.startStop.setEnabled(true);
        this.setInputsEnabled(!running);
    }

    private void setInputsEnabled(boolean enabled) {
        JComponent[] inputs = {this.accounts, this.addAccount, this.transports, this.proxy, this.target};
        for (JComponent input : inputs) {
            input.setEnabled(enabled);
        }
    }

    private void signIn() {
        this.addAccount.setEnabled(false);

        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(this), "Sign in to Xbox Live");
        BACKGROUND.execute(() -> {
            try {
                Account account = AuthHandler.login(this.gameVersion, code -> SwingUtilities.invokeLater(() -> showSignIn(dialog, code)));
                if (this.accountSettings.isRemember()) {
                    AuthHandler.saveAccount(account);
                }

                JsonObject json = account.toJson();
                SwingUtilities.invokeLater(() -> {
                    dialog.dispose();
                    UIAccount entry = new UIAccount(json);
                    this.accounts.addItem(entry);
                    this.accounts.setSelectedItem(entry);
                });
            } catch (TimeoutException e) {
                this.signInFailed(dialog, "The sign-in code expired before it was used. Please try again.");
            } catch (IOException e) {
                log.error("Unable to reach Microsoft to sign in", e);
                this.signInFailed(dialog, "Unable to reach Microsoft's sign-in servers. Check your connection and try again.\n\n" + e.getMessage());
            } catch (Exception e) {
                log.error("Unable to sign in", e);
                this.signInFailed(dialog, "Unable to sign in:\n" + e.getMessage());
            } finally {
                SwingUtilities.invokeLater(() -> this.addAccount.setEnabled(!this.running));
            }
        });
    }

    private void signInFailed(JDialog dialog, String message) {
        SwingUtilities.invokeLater(() -> {
            dialog.dispose();
            JOptionPane.showMessageDialog(this, message, "Sign in", JOptionPane.ERROR_MESSAGE);
        });
    }

    private static void showSignIn(JDialog dialog, MsaDeviceCode code) {
        String verification = code.getVerificationUri();
        char separator = URI.create(verification).getQuery() == null ? '?' : '&';
        URI uri = URI.create(verification + separator + "otc=" + code.getUserCode());

        JLabel instructions = new JLabel("<html><div style='text-align:center'>"
                + "Scan the code with your phone, or open the link in a browser.<br>"
                + "Your code is <b>" + code.getUserCode() + "</b></div></html>", SwingConstants.CENTER);

        JPanel content = new JPanel(new BorderLayout(0, 10));
        content.setBorder(BorderFactory.createEmptyBorder(12, 16, 12, 16));
        content.add(instructions, BorderLayout.NORTH);
        try {
            content.add(new QRCodePanel(qrCode(uri.toString())), BorderLayout.CENTER);
        } catch (WriterException e) {
            log.warn("Unable to draw the sign-in QR code", e);
        }
        content.add(signInButtons(dialog, uri), BorderLayout.SOUTH);

        dialog.setContentPane(content);
        dialog.pack();
        dialog.setLocationRelativeTo(dialog.getOwner());
        dialog.setVisible(true);
    }

    private static JPanel signInButtons(JDialog dialog, URI uri) {
        JButton open = new JButton("Open in browser");
        open.addActionListener(ignored -> {
            try {
                Desktop.getDesktop().browse(uri);
            } catch (Exception e) {
                copyLink(dialog, uri);
            }
        });

        JButton copy = new JButton("Copy link");
        copy.addActionListener(ignored -> copyLink(dialog, uri));

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 6, 0));
        buttons.add(open);
        buttons.add(copy);

        return buttons;
    }

    private static void copyLink(Component parent, URI uri) {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(uri.toString()), null);
        JOptionPane.showMessageDialog(parent, "The sign-in link is on the clipboard.", "Sign in", JOptionPane.INFORMATION_MESSAGE);
    }

    private static BufferedImage qrCode(String text) throws WriterException {
        BitMatrix matrix = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0);
        BufferedImage image = new BufferedImage(matrix.getWidth(), matrix.getHeight(), BufferedImage.TYPE_BYTE_BINARY);

        for (int x = 0; x < matrix.getWidth(); x++) {
            for (int y = 0; y < matrix.getHeight(); y++) {
                image.setRGB(x, y, matrix.get(x, y) ? Color.BLACK.getRGB() : Color.WHITE.getRGB());
            }
        }

        return image;
    }

    /**
     * What the bar asks of the window. Both run on a background thread.
     */
    public interface Listener {

        void start(Settings settings) throws Exception;

        void stop();
    }

    /**
     * What the proxy is started with.
     */
    public record Settings(Transport transport, Configuration.Address proxy, Configuration.Address target, @Nullable JsonObject account) {
    }

    private static class QRCodePanel extends JComponent {

        private final BufferedImage image;

        QRCodePanel(BufferedImage image) {
            this.image = image;
            this.setPreferredSize(new Dimension(image.getWidth() * 6 + 24, image.getHeight() * 6 + 24));
        }

        @Override
        protected void paintComponent(Graphics g) {
            int size = Math.min(this.getWidth(), this.getHeight());
            int x = (this.getWidth() - size) / 2;
            int y = (this.getHeight() - size) / 2;

            Graphics2D g2 = (Graphics2D) g.create();
            g2.setColor(Color.WHITE);
            g2.fillRect(x, y, size, size);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            g2.drawImage(this.image, x + 12, y + 12, size - 24, size - 24, null);
            g2.dispose();
        }
    }

    private class AccountRenderer extends DefaultListCellRenderer {

        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
            JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
            if (value instanceof UIAccount account && account.json != null) {
                label.setIcon(account.icon);
            }

            return label;
        }
    }

    private class UIAccount {

        private static final int ICON_SIZE = 20;
        private static final Icon BLANK_ICON = new ImageIcon(new BufferedImage(ICON_SIZE, ICON_SIZE, BufferedImage.TYPE_INT_ARGB));

        private final JsonObject json;
        private final AccountIdentity identity;

        private Icon icon = BLANK_ICON;

        UIAccount(@Nullable JsonObject json) {
            this.json = json;
            this.identity = json == null ? null : AccountIdentity.of(json);
            if (json != null) {
                BACKGROUND.execute(this::loadIcon);
            }
        }

        @Nullable
        JsonObject json() {
            return this.json;
        }

        private void loadIcon() {
            try {
                String xuid = this.identity.xuid();
                BufferedImage gamerpic = xuid == null ? null : GamerpicCache.get(xuid, ICON_SIZE);
                if (gamerpic == null) {
                    Account account = AuthHandler.fromJson(this.json, ConnectionBar.this.gameVersion);
                    gamerpic = account.fetchGamerpic(ICON_SIZE);
                    if (gamerpic == null) {
                        return;
                    }

                    if (xuid != null) {
                        GamerpicCache.put(xuid, ICON_SIZE, gamerpic);
                    }
                }

                Icon loaded = new ImageIcon(gamerpic);
                SwingUtilities.invokeLater(() -> {
                    this.icon = loaded;
                    ConnectionBar.this.accounts.repaint();
                });
            } catch (Exception e) {
                log.warn("Unable to fetch the gamerpic of {}: {}", this.identity, e.toString());
            }
        }

        @Override
        public String toString() {
            return this.identity == null ? "Offline (no account)" : this.identity.displayName();
        }
    }
}
