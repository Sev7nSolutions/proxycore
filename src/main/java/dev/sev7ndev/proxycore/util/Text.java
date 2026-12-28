package dev.sev7ndev.proxycore.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

public final class Text {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
            .character('§')
            .hexColors()
            .useUnusualXRepeatedCharacterHexFormat()
            .build();

    private Text() {
    }

    public static String apply(String s, Object... kv) {
        if (s == null) return "";
        for (int i = 0; i + 1 < kv.length; i += 2) {
            s = s.replace("{" + kv[i] + "}", String.valueOf(kv[i + 1]));
        }
        return s;
    }

    public static Component mm(String s, Object... kv) {
        try {
            return MM.deserialize(apply(s, kv));
        } catch (Exception e) {
            return Component.text(apply(s, kv));
        }
    }

    public static String serialize(Component c) {
        return MM.serialize(c);
    }

    public static String escape(String s) {
        return MM.escapeTags(s);
    }

    public static String legacy(String miniMessage, Object... kv) {
        return LEGACY.serialize(mm(miniMessage, kv));
    }

    public static String plain(Component c) {
        return PlainTextComponentSerializer.plainText().serialize(c);
    }

    public static String toHtml(Component component) {
        StringBuilder sb = new StringBuilder();
        render(component, Style.empty(), sb);
        return sb.toString();
    }

    private static void render(Component c, Style parent, StringBuilder sb) {
        Style style = c.style().merge(parent, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
        if (c instanceof TextComponent t && !t.content().isEmpty()) {
            StringBuilder css = new StringBuilder();
            TextColor color = style.color();
            if (color != null) css.append("color:").append(color.asHexString()).append(';');
            if (style.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE) css.append("font-weight:700;");
            if (style.decoration(TextDecoration.ITALIC) == TextDecoration.State.TRUE) css.append("font-style:italic;");
            String deco = "";
            if (style.decoration(TextDecoration.UNDERLINED) == TextDecoration.State.TRUE) deco += " underline";
            if (style.decoration(TextDecoration.STRIKETHROUGH) == TextDecoration.State.TRUE) deco += " line-through";
            if (!deco.isEmpty()) css.append("text-decoration:").append(deco.trim()).append(';');
            boolean obf = style.decoration(TextDecoration.OBFUSCATED) == TextDecoration.State.TRUE;
            sb.append("<span");
            if (obf) sb.append(" class=\"obf\"");
            if (!css.isEmpty()) sb.append(" style=\"").append(css).append('"');
            sb.append('>').append(htmlEscape(t.content()).replace("\n", "<br>")).append("</span>");
        }
        for (Component child : c.children()) render(child, style, sb);
    }

    public static String htmlEscape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '&' -> sb.append("&amp;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(ch);
            }
        }
        return sb.toString();
    }

    public static String formatDuration(long seconds) {
        if (seconds < 60) return seconds + "s";
        long m = seconds / 60, s = seconds % 60;
        if (m < 60) return m + "m " + s + "s";
        long h = m / 60;
        m %= 60;
        if (h < 24) return h + "h " + m + "m";
        return (h / 24) + "d " + (h % 24) + "h";
    }
}
