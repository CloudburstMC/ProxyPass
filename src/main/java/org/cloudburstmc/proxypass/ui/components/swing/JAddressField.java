package org.cloudburstmc.proxypass.ui.components.swing;

import com.formdev.flatlaf.FlatClientProperties;

import javax.swing.*;
import java.awt.*;

/**
 * A host and a port side by side.
 */
public class JAddressField extends JPanel {

    private final JTextField host;
    private final JSpinner port;

    public JAddressField(String host, int port) {
        super(new BorderLayout(4, 0));
        this.host = new JTextField(host, 14);
        this.host.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "Host");

        this.port = new JSpinner(new SpinnerNumberModel(port, 1, 65535, 1));
        this.port.setEditor(new JSpinner.NumberEditor(this.port, "#0"));
        this.port.setPreferredSize(new Dimension(84, this.port.getPreferredSize().height));

        this.add(this.host, BorderLayout.CENTER);
        this.add(this.port, BorderLayout.EAST);
    }

    public String getHost() {
        return this.host.getText().trim();
    }

    public int getPort() {
        return (int) this.port.getValue();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        this.host.setEnabled(enabled);
        this.port.setEnabled(enabled);
    }

    @Override
    public void setToolTipText(String text) {
        super.setToolTipText(text);
        this.host.setToolTipText(text);
        this.port.setToolTipText(text);
    }
}
