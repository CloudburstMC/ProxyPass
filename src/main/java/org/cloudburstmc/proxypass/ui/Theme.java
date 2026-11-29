package org.cloudburstmc.proxypass.ui;

import com.formdev.flatlaf.FlatLaf;
import lombok.experimental.UtilityClass;

import javax.swing.*;
import java.awt.*;

/**
 * Colors and fonts that follow the active look and feel, light or dark.
 */
@UtilityClass
public class Theme {

    /**
     * Tweaks to the look and feel, after it is set up.
     */
    public void install() {
        Color background = UIManager.getColor("Table.background");
        Color stripe = FlatLaf.isLafDark() ? blend(background, Color.WHITE, 0.035) : blend(background, Color.BLACK, 0.03);
        UIManager.put("Table.alternateRowColor", stripe);

        Color selection = UIManager.getColor("Table.selectionBackground");
        for (String component : new String[]{"Table", "List", "Tree"}) {
            UIManager.put(component + ".selectionInactiveBackground", blend(background, selection, 0.55));
            UIManager.put(component + ".selectionInactiveForeground", UIManager.getColor("Table.selectionForeground"));
        }

        UIManager.put("Table.showHorizontalLines", false);
        UIManager.put("Table.showVerticalLines", false);
        UIManager.put("Component.arc", 6);
        UIManager.put("Button.arc", 6);
        UIManager.put("TextComponent.arc", 6);
    }

    public Color clientbound() {
        return pick(0x5AA9FF, 0x1565C0);
    }

    public Color serverbound() {
        return pick(0xE5A54B, 0xA35F00);
    }

    public Color connected() {
        return pick(0x5FB865, 0x2E7D32);
    }

    public Color warning() {
        return pick(0xF07178, 0xC62828);
    }

    public Color muted() {
        return UIManager.getColor("Label.disabledForeground");
    }

    public Color jsonKey() {
        return pick(0xC77DDB, 0x8E24AA);
    }

    public Color jsonString() {
        return pick(0x6AAB73, 0x2E7D32);
    }

    public Color jsonNumber() {
        return pick(0x2AACB8, 0x00838F);
    }

    public Color jsonLiteral() {
        return pick(0xCF8E6D, 0xBF5B00);
    }

    public String hex(Color color) {
        return String.format("#%06X", color.getRGB() & 0xFFFFFF);
    }

    public Font monospaced(Component reference) {
        return new Font(Font.MONOSPACED, Font.PLAIN, reference.getFont().getSize());
    }

    private Color blend(Color base, Color with, double amount) {
        return new Color(
                (int) (base.getRed() + (with.getRed() - base.getRed()) * amount),
                (int) (base.getGreen() + (with.getGreen() - base.getGreen()) * amount),
                (int) (base.getBlue() + (with.getBlue() - base.getBlue()) * amount)
        );
    }

    private Color pick(int dark, int light) {
        return new Color(FlatLaf.isLafDark() ? dark : light);
    }
}
