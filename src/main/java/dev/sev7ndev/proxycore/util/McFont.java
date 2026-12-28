package dev.sev7ndev.proxycore.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextDecoration;

public final class McFont {

    private McFont() {
    }

    public static int width(char c) {
        return switch (c) {
            case ' ' -> 4;
            case '!', ',', '.', ':', ';', 'i', '|', '\'' -> 2;
            case '`', 'l' -> 3;
            case '"', '(', ')', '*', 'I', '[', ']', 't', '{', '}', 'ł' -> 4;
            case '<', '>', 'f', 'k' -> 5;
            case '@', '~' -> 7;
            case '█' -> 9;
            case '•' -> 4;
            default -> 6;
        };
    }

    public static int width(Component component) {
        return width(component, Style.empty());
    }

    private static int width(Component c, Style parent) {
        Style style = c.style().merge(parent, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
        int w = 0;
        if (c instanceof TextComponent t) {
            boolean bold = style.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE;
            for (char ch : t.content().toCharArray()) {
                if (ch == '\n') continue;
                w += width(ch) + (bold ? 1 : 0);
            }
        }
        for (Component child : c.children()) w += width(child, style);
        return w;
    }

    public static String pad(int px) {
        if (px <= 0) return "";
        int bold = 0;
        while (bold < 4 && ((px - bold * 5) < 0 || (px - bold * 5) % 4 != 0)) bold++;
        int normal;
        if (bold == 4) {
            bold = 0;
            normal = (px + 3) / 4;
        } else {
            normal = (px - bold * 5) / 4;
        }
        StringBuilder sb = new StringBuilder("<reset>");
        sb.append(" ".repeat(normal));
        if (bold > 0) sb.append("<bold>").append(" ".repeat(bold)).append("</bold>");
        return sb.toString();
    }
}
