package org.cloudburstmc.proxypass.ui.components;

import org.cloudburstmc.proxypass.capture.CaptureHeader;
import org.junit.jupiter.api.Test;

import javax.swing.*;
import java.io.File;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SessionsPanelTest {

    @Test
    void aJoiningPlayerDoesNotTakeTheViewFromACapture() {
        SessionsPanel panel = panel(new AtomicInteger());
        SessionView capture = panel.add(header("Steve"), Path.of("steve.jsonl"));

        SessionView live = panel.add(header("Alex"), null);

        assertSame(capture, selected(panel), "the capture being read stays in view");
        assertTrue(live.isConnected());
    }

    @Test
    void aJoiningPlayerIsShownWhenNothingIsBeingRead() {
        SessionsPanel panel = panel(new AtomicInteger());
        SessionView first = panel.add(header("Steve"), null);
        first.markDisconnected();

        SessionView second = panel.add(header("Alex"), null);

        assertSame(second, selected(panel));
    }

    @Test
    void closingASessionSelectsTheNextAndStopsItsFeed() {
        AtomicInteger changes = new AtomicInteger();
        SessionsPanel panel = panel(changes);
        SessionView older = panel.add(header("Steve"), Path.of("steve.jsonl"));
        SessionView newer = panel.add(header("Alex"), Path.of("alex.jsonl"));
        boolean[] fed = {true};
        newer.setOnClosed(() -> fed[0] = false);
        int before = changes.get();

        panel.close(newer);

        assertFalse(fed[0], "whatever fed the view was told to stop");
        assertSame(older, selected(panel));
        assertEquals(before + 1, changes.get(), "the window was told, to update its count");
        assertEquals(0, newer.packetCount(), "the closed view let go of its packets");
    }

    @Test
    void theCloseShortcutClosesTheSessionInView() {
        SessionsPanel panel = panel(new AtomicInteger());
        SessionView older = panel.add(header("Steve"), Path.of("steve.jsonl"));
        panel.add(header("Alex"), Path.of("alex.jsonl"));

        panel.getActionMap().get("shortcut-W").actionPerformed(null);

        assertSame(older, selected(panel), "the other session is shown");
    }

    @Test
    void closingALiveSessionTakesItOutOfTheLiveCount() {
        SessionsPanel panel = panel(new AtomicInteger());
        SessionView live = panel.add(header("Steve"), null);
        assertEquals(1, panel.liveCount());

        panel.close(live);

        assertEquals(0, panel.liveCount());
    }

    private static SessionsPanel panel(AtomicInteger changes) {
        return new SessionsPanel(new File("sessions"), changes::incrementAndGet);
    }

    private static CaptureHeader header(String player) {
        return new CaptureHeader(player, "123", "1.26.60", 2225, Instant.parse("2026-11-28T00:00:00Z"));
    }

    private static SessionView selected(SessionsPanel panel) {
        JList<?> list = Components.find(panel, JList.class);
        return (SessionView) list.getSelectedValue();
    }
}
