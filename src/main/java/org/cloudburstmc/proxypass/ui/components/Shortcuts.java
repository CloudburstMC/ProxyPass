package org.cloudburstmc.proxypass.ui.components;

import lombok.experimental.UtilityClass;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;

/**
 * Keyboard shortcuts with the platform's menu key.
 */
@UtilityClass
public class Shortcuts {

    /**
     * Runs the action when the key is pressed with the menu key while the component is in view.
     */
    public void bind(JComponent component, int key, Runnable action) {
        KeyStroke stroke = KeyStroke.getKeyStroke(key, Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx());
        String name = "shortcut-" + KeyEvent.getKeyText(key);
        component.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(stroke, name);
        component.getActionMap().put(name, action(action));
    }

    /**
     * The shortcut as people read it, such as Ctrl+O.
     */
    public String text(int key) {
        int mask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        return InputEvent.getModifiersExText(mask) + "+" + KeyEvent.getKeyText(key);
    }

    public Action action(Runnable action) {
        return new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                action.run();
            }
        };
    }
}
