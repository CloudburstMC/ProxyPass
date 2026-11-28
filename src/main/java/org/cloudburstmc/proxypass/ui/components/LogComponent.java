package org.cloudburstmc.proxypass.ui.components;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.cloudburstmc.proxypass.ui.Theme;

import javax.swing.*;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultCaret;
import java.awt.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * The proxy's log, at or above a chosen level. Keeps the most recent lines only.
 */
public class LogComponent extends JPanel {

    private static final int MAX_LINES = 5000;
    private static final Level[] LEVELS = {Level.ERROR, Level.WARN, Level.INFO, Level.DEBUG, Level.TRACE};

    private final Deque<Line> lines = new ArrayDeque<>();
    private final JTextArea area = new JTextArea();
    private final JScrollPane scroll = new JScrollPane(this.area);
    private final JComboBox<Level> level = new JComboBox<>(LEVELS);

    private Level threshold = Level.INFO;

    public LogComponent() {
        super(new BorderLayout());

        this.level.setSelectedItem(this.threshold);
        this.level.setMaximumSize(this.level.getPreferredSize());
        this.level.addActionListener(ignored -> {
            if (this.level.getSelectedItem() instanceof Level selected) {
                this.threshold = selected;
                this.redraw();
            }
        });

        JButton clear = new JButton("Clear");
        clear.addActionListener(ignored -> {
            this.lines.clear();
            this.redraw();
        });

        JToolBar bar = new JToolBar();
        bar.setFloatable(false);
        bar.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        bar.add(new JLabel("Show "));
        bar.add(this.level);
        bar.add(new JLabel(" and more severe"));
        bar.add(Box.createHorizontalGlue());
        bar.add(clear);
        this.add(bar, BorderLayout.NORTH);

        this.area.setEditable(false);
        ((DefaultCaret) this.area.getCaret()).setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
        this.area.setFont(Theme.monospaced(this.area));
        this.area.setMargin(new Insets(6, 8, 6, 8));
        this.add(this.scroll, BorderLayout.CENTER);

        this.attachAppender();
    }

    private void attachAppender() {
        LoggerContext context = (LoggerContext) LogManager.getContext(false);
        Configuration config = context.getConfiguration();
        PatternLayout layout = PatternLayout.newBuilder()
                .setPattern("%d{HH:mm:ss} %-5level %msg%n%throwable")
                .setConfiguration(config)
                .build();

        AbstractAppender appender = new AbstractAppender("ProxyPassWindow", null, layout, false, Property.EMPTY_ARRAY) {
            @Override
            public void append(LogEvent event) {
                String text = new String(this.getLayout().toByteArray(event), StandardCharsets.UTF_8);
                Line line = new Line(event.getLevel(), text);
                SwingUtilities.invokeLater(() -> LogComponent.this.add(line));
            }
        };

        appender.start();
        config.addAppender(appender);
        config.getRootLogger().addAppender(appender, null, null);
        context.updateLoggers();
    }

    private void add(Line line) {
        boolean following = this.isAtBottom();
        this.lines.addLast(line);
        if (this.lines.size() > MAX_LINES) {
            Line dropped = this.lines.removeFirst();
            if (this.shows(dropped)) {
                this.removeFirstLines(dropped.text());
            }
        }

        if (this.shows(line)) {
            this.area.append(line.text());
            if (following) {
                this.scrollToEnd();
            }
        }
    }

    private void removeFirstLines(String text) {
        try {
            this.area.getDocument().remove(0, Math.min(text.length(), this.area.getDocument().getLength()));
        } catch (BadLocationException ignored) {
            // Nothing left to remove
        }
    }

    private void redraw() {
        StringBuilder text = new StringBuilder();
        for (Line line : this.lines) {
            if (this.shows(line)) {
                text.append(line.text());
            }
        }

        this.area.setText(text.toString());
        this.scrollToEnd();
    }

    private boolean shows(Line line) {
        return line.level().isMoreSpecificThan(this.threshold);
    }

    private boolean isAtBottom() {
        JScrollBar bar = this.scroll.getVerticalScrollBar();
        return bar.getValue() + bar.getVisibleAmount() >= bar.getMaximum() - this.area.getFont().getSize() * 2;
    }

    private void scrollToEnd() {
        SwingUtilities.invokeLater(() -> {
            JScrollBar bar = this.scroll.getVerticalScrollBar();
            bar.setValue(bar.getMaximum());
        });
    }

    private record Line(Level level, String text) {
    }
}
