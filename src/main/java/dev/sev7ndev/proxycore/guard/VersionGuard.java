package dev.sev7ndev.proxycore.guard;

import dev.sev7ndev.proxycore.util.Lang;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import dev.sev7ndev.proxycore.ProxyCore;
import dev.sev7ndev.proxycore.util.Text;
import dev.sev7ndev.proxycore.util.Versions;

import java.util.HashSet;
import java.util.Set;

public final class VersionGuard {

    private final ProxyCore plugin;
    private volatile ProtocolVersion min = ProtocolVersion.MINIMUM_VERSION;
    private volatile ProtocolVersion max = ProtocolVersion.MAXIMUM_VERSION;
    private volatile Set<Integer> blocked = Set.of();
    private volatile boolean enabled;

    public VersionGuard(ProxyCore plugin) {
        this.plugin = plugin;
    }

    public void reload() {
        var c = plugin.protocolConfig();
        enabled = c.getBoolean("enabled", true);
        min = Versions.parse(c.getString("min-version", "oldest"), ProtocolVersion.MINIMUM_VERSION);
        max = Versions.parse(c.getString("max-version", "latest"), ProtocolVersion.MAXIMUM_VERSION);
        Set<Integer> b = new HashSet<>();
        for (String s : c.getStringList("blocked-versions")) {
            ProtocolVersion v = Versions.parse(s, null);
            if (v != null) b.add(v.getProtocol());
        }
        blocked = b;
    }

    public boolean isAllowed(ProtocolVersion v) {
        if (!enabled) return true;
        int p = v.getProtocol();
        return p >= min.getProtocol() && p <= max.getProtocol() && !blocked.contains(p);
    }

    public String minName() {
        return Versions.lowName(min);
    }

    public String maxName() {
        return Versions.name(max);
    }

    public String pingText() {
        return plugin.protocolConfig().getString("ping-version-text", "<red>{min} - {max}");
    }

    @Subscribe(priority = Short.MAX_VALUE)
    public void onPreLogin(PreLoginEvent e) {
        if (!e.getResult().isAllowed()) return;
        ProtocolVersion v = e.getConnection().getProtocolVersion();
        if (isAllowed(v)) return;
        e.setResult(PreLoginEvent.PreLoginComponentResult.denied(Text.mm(
                plugin.protocolConfig().getString("kick-message", Lang.t("<red>Nieobsługiwana wersja", "<red>Unsupported version")),
                "min", minName(), "max", maxName(), "version", v.isUnknown() ? "?" : Versions.name(v))));
    }
}
