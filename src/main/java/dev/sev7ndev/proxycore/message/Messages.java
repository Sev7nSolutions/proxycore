package dev.sev7ndev.proxycore.message;

import dev.sev7ndev.proxycore.util.Lang;

import dev.sev7ndev.proxycore.ProxyCore;
import dev.sev7ndev.proxycore.util.Text;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;

import java.time.Duration;
import java.util.List;

public final class Messages {

    private final ProxyCore plugin;

    public Messages(ProxyCore plugin) {
        this.plugin = plugin;
    }

    public String prefix() {
        return plugin.messagesConfig().getString("prefix", "");
    }

    public String raw(String key) {
        Object o = plugin.messagesConfig().get(key);
        if (o == null) return Lang.t("<red>[MineVelocity] brak wiadomości: ", "<red>[MineVelocity] missing message: ") + key;
        String s;
        if (o instanceof List<?> list) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append("<newline>");
                sb.append(list.get(i));
            }
            s = sb.toString();
        } else {
            s = String.valueOf(o);
        }
        return s.replace("{prefix}", prefix());
    }

    public Component get(String key, Object... kv) {
        return Text.mm(raw(key), kv);
    }

    public void send(Audience audience, String key, Object... kv) {
        String r = raw(key);
        if (r.isBlank()) return;
        audience.sendMessage(Text.mm(r, kv));
    }

    public void actionBar(Audience audience, String key, Object... kv) {
        String r = raw(key);
        if (r.isBlank()) return;
        audience.sendActionBar(Text.mm(r, kv));
    }

    public void title(Audience audience, String base, long fadeIn, long stay, long fadeOut, Object... kv) {
        String t = plugin.messagesConfig().getString(base + ".title", "");
        String s = plugin.messagesConfig().getString(base + ".subtitle", "");
        if (t.isBlank() && s.isBlank()) return;
        audience.showTitle(Title.title(
                Text.mm(t.replace("{prefix}", prefix()), kv),
                Text.mm(s.replace("{prefix}", prefix()), kv),
                Title.Times.times(Duration.ofMillis(fadeIn), Duration.ofMillis(stay), Duration.ofMillis(fadeOut))));
    }
}
