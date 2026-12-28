package dev.sev7ndev.proxycore.motd;

import dev.sev7ndev.proxycore.util.Lang;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.util.Favicon;
import dev.sev7ndev.proxycore.ProxyCore;
import dev.sev7ndev.proxycore.config.YamlConfig;
import dev.sev7ndev.proxycore.util.Text;
import dev.sev7ndev.proxycore.util.Versions;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

public final class MotdService {

    private static final UUID ZERO = new UUID(0, 0);

    private final ProxyCore plugin;
    private final AtomicInteger cycle = new AtomicInteger();
    private volatile Favicon favicon;

    public MotdService(ProxyCore plugin) {
        this.plugin = plugin;
    }

    public void reload() {
        favicon = null;
        String name = plugin.motdConfig().getString("favicon", "server-icon.png");
        if (name.isBlank()) return;
        Path p = plugin.dataDir().resolve(name);
        if (!Files.exists(p)) return;
        try {
            favicon = Favicon.create(p);
        } catch (Exception e) {
            plugin.logger().warn(Lang.t("Nie można wczytać ikony {} (musi być PNG 64x64): {}", "Cannot load icon {} (must be a 64x64 PNG): {}"), p, e.getMessage());
        }
    }

    public String[] pickLines() {
        List<Map<String, Object>> motds = plugin.motdConfig().getMapList("motds");
        if (motds.isEmpty()) return new String[]{"", ""};
        Map<String, Object> m;
        if ("CYCLE".equalsIgnoreCase(plugin.motdConfig().getString("mode", "RANDOM"))) {
            m = motds.get(Math.floorMod(cycle.getAndIncrement(), motds.size()));
        } else {
            m = motds.get(ThreadLocalRandom.current().nextInt(motds.size()));
        }
        return new String[]{String.valueOf(m.getOrDefault("line1", "")), String.valueOf(m.getOrDefault("line2", ""))};
    }

    @Subscribe(priority = -100)
    public void onPing(ProxyPingEvent e) {
        YamlConfig m = plugin.motdConfig();
        YamlConfig cfg = plugin.config();
        ServerPing ping = e.getPing();
        ServerPing.Builder b = ping.asBuilder();
        ProtocolVersion pv = e.getConnection().getProtocolVersion();
        boolean maintenance = cfg.getBoolean("maintenance.enabled", false);

        int online = plugin.proxy().getPlayerCount();
        int realMax = ping.getPlayers().map(ServerPing.Players::getMax).orElse(0);
        int shownOnline = online + m.getInt("players.online-offset", 0);
        int shownMax = switch (m.getString("players.max-mode", "FIXED").toUpperCase()) {
            case "ONLINE_PLUS_ONE" -> shownOnline + 1;
            case "REAL" -> realMax;
            default -> m.getInt("players.max", realMax);
        };
        Object[] ph = {"online", shownOnline, "max", shownMax,
                "version", pv.isUnknown() ? "?" : Versions.name(pv),
                "min", plugin.versionGuard().minName(), "maxver", plugin.versionGuard().maxName()};

        if (maintenance) {
            b.description(Text.mm(cfg.getString("maintenance.motd.line1", "") + "\n" + cfg.getString("maintenance.motd.line2", ""), ph));
        } else if (m.getBoolean("enabled", true)) {
            String[] lines = pickLines();
            b.description(Text.mm(lines[0] + "\n" + lines[1], ph));
        }

        if (m.getBoolean("enabled", true)) {
            b.onlinePlayers(shownOnline);
            b.maximumPlayers(shownMax);
            if (m.getBoolean("hover.enabled", true)) {
                List<String> hover = m.getStringList("hover.lines");
                ServerPing.SamplePlayer[] sample = new ServerPing.SamplePlayer[hover.size()];
                for (int i = 0; i < hover.size(); i++) {
                    sample[i] = new ServerPing.SamplePlayer(Text.legacy(hover.get(i), ph), ZERO);
                }
                b.clearSamplePlayers();
                b.samplePlayers(sample);
            }
            if (favicon != null) b.favicon(favicon);
        }

        boolean allowed = plugin.versionGuard().isAllowed(pv);
        if (maintenance) {
            b.version(new ServerPing.Version(-1, Text.legacy(cfg.getString("maintenance.version-text", "<red>Przerwa"), ph)));
        } else if (!allowed) {
            b.version(new ServerPing.Version(-1, Text.legacy(plugin.versionGuard().pingText(), ph)));
        } else {
            String text = m.getString("version.text", "");
            if (!text.isBlank()) {
                int protocol = m.getBoolean("version.always-show", false) ? -1 : pv.getProtocol();
                b.version(new ServerPing.Version(protocol, Text.legacy(text, ph)));
            }
        }
        e.setPing(b.build());
    }
}
