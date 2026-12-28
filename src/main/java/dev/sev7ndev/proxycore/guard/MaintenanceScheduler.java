package dev.sev7ndev.proxycore.guard;

import dev.sev7ndev.proxycore.util.Lang;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.scheduler.ScheduledTask;
import dev.sev7ndev.proxycore.ProxyCore;
import dev.sev7ndev.proxycore.config.YamlConfig;
import dev.sev7ndev.proxycore.util.Durations;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;

import java.io.IOException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

public final class MaintenanceScheduler {

    private static final int[] FINAL_SECONDS = {30, 10, 5, 4, 3, 2, 1};

    private final ProxyCore plugin;
    private final Set<Long> announced = new HashSet<>();
    private final BossBar bar = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
    private final Set<Player> barViewers = new HashSet<>();
    private ScheduledTask task;
    private long announcedFor;

    public MaintenanceScheduler(ProxyCore plugin) {
        this.plugin = plugin;
    }

    private YamlConfig cfg() {
        return plugin.config();
    }

    public void start() {
        task = plugin.proxy().getScheduler().buildTask(plugin, this::tick).repeat(1, TimeUnit.SECONDS).schedule();
    }

    public void stop() {
        if (task != null) task.cancel();
        hideBar();
    }

    public long startAt() {
        return cfg().getLong("maintenance.schedule.start", 0);
    }

    public long endAt() {
        return cfg().getLong("maintenance.schedule.end", 0);
    }

    public String reason() {
        return cfg().getString("maintenance.schedule.reason", "");
    }

    public synchronized void schedule(long start, long end, String reason) throws IOException {
        long now = System.currentTimeMillis();
        if (start > 0 && start <= now) throw new IllegalArgumentException(Lang.t("Początek przerwy musi być w przyszłości", "Maintenance start must be in the future"));
        if (end > 0 && end <= Math.max(now, start)) throw new IllegalArgumentException(Lang.t("Koniec musi być po początku przerwy", "The end must be after the maintenance start"));
        cfg().set("maintenance.schedule.start", start);
        cfg().set("maintenance.schedule.end", end);
        cfg().set("maintenance.schedule.reason", reason == null ? "" : reason);
        cfg().save();
        announced.clear();
        announcedFor = start;
    }

    public synchronized void cancel() throws IOException {
        cfg().set("maintenance.schedule.start", 0L);
        cfg().set("maintenance.schedule.end", 0L);
        cfg().set("maintenance.schedule.reason", "");
        cfg().save();
        announced.clear();
        hideBar();
        broadcast("maintenance.cancelled");
    }

    public Map<String, Object> status() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", cfg().getBoolean("maintenance.enabled", false));
        m.put("start", startAt());
        m.put("end", endAt());
        m.put("reason", reason());
        m.put("now", System.currentTimeMillis());
        return m;
    }

    // ================================================================== tick

    private synchronized void tick() {
        long now = System.currentTimeMillis();
        long start = startAt();
        long end = endAt();
        boolean active = cfg().getBoolean("maintenance.enabled", false);

        if (start > 0) {
            if (start != announcedFor) {
                announced.clear();
                announcedFor = start;
            }
            long left = start - now;
            if (left > 0) {
                countdown(left);
                return;
            }
            // czas start — włączamy przerwę
            hideBar();
            cfg().set("maintenance.enabled", true);
            cfg().set("maintenance.schedule.start", 0L);
            save();
            broadcast("maintenance.started");
            plugin.logger().warn(Lang.t("Planowana przerwa techniczna rozpoczęta{}.", "Scheduled maintenance started{}."),
                    end > 0 ? Lang.t(" (koniec o ", " (ends at ") +new java.text.SimpleDateFormat("dd.MM HH:mm").format(new java.util.Date(end)) + ")" : "");
            plugin.reload();
            return;
        }
        if (active && end > 0 && now >= end) {
            cfg().set("maintenance.enabled", false);
            cfg().set("maintenance.schedule.end", 0L);
            cfg().set("maintenance.schedule.reason", "");
            save();
            plugin.logger().info(Lang.t("Planowana przerwa techniczna zakończona — serwer znów otwarty.", "Scheduled maintenance ended — the server is open again."));
            plugin.reload();
        }
    }

    private void countdown(long left) {
        String reason = reason();
        List<Integer> minutes = cfg().getStringList("maintenance.schedule.announce-minutes").stream()
                .map(s -> {
                    try {
                        return Integer.parseInt(s.trim());
                    } catch (NumberFormatException e) {
                        return -1;
                    }
                }).filter(n -> n > 0).toList();
        for (int m : minutes) {
            long mark = m * 60_000L;
            if (left <= mark && left > mark - 1_500 && announced.add(mark)) {
                broadcast("maintenance.countdown", "time", Durations.format(mark), "reason", reason);
            }
        }
        for (int s : FINAL_SECONDS) {
            long mark = s * 1_000L;
            if (left <= mark && left > mark - 1_500 && announced.add(mark)) {
                broadcast("maintenance.countdown", "time", s + "s", "reason", reason);
            }
        }

        long barWindow = cfg().getLong("maintenance.schedule.bossbar-minutes", 10) * 60_000L;
        if (barWindow > 0 && left <= barWindow) {
            bar.name(plugin.messages().get("maintenance.bossbar", "time", Durations.format(left + 999), "reason", reason));
            bar.progress(Math.max(0f, Math.min(1f, left / (float) barWindow)));
            for (Player p : plugin.proxy().getAllPlayers()) {
                if (barViewers.add(p)) p.showBossBar(bar);
            }
            barViewers.removeIf(p -> !p.isActive());
        } else {
            hideBar();
        }
    }

    private void hideBar() {
        for (Player p : barViewers) p.hideBossBar(bar);
        barViewers.clear();
    }

    private void broadcast(String key, Object... kv) {
        Component msg = plugin.messages().get(key, kv);
        for (Player p : plugin.proxy().getAllPlayers()) p.sendMessage(msg);
    }

    private void save() {
        try {
            cfg().save();
        } catch (IOException e) {
            plugin.logger().error(Lang.t("Nie można zapisać config.yml", "Cannot save config.yml"), e);
        }
    }
}
