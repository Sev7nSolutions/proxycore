package dev.sev7ndev.proxycore.auth;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.scheduler.ScheduledTask;
import dev.sev7ndev.proxycore.ProxyCore;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;

import java.util.concurrent.TimeUnit;

final class AuthSession {

    final Player player;
    final boolean registered;
    volatile int attempts;
    volatile boolean busy;

    private final ProxyCore plugin;
    private final int timeout;
    private final int reminder;
    private int elapsed;
    private ScheduledTask task;
    private BossBar bar;

    AuthSession(ProxyCore plugin, Player player, boolean registered) {
        this.plugin = plugin;
        this.player = player;
        this.registered = registered;
        this.timeout = Math.max(10, plugin.authConfig().getInt("login.timeout-seconds", 60));
        this.reminder = Math.max(3, plugin.authConfig().getInt("login.reminder-interval-seconds", 10));
    }

    void start() {
        if (plugin.authConfig().getBoolean("login.bossbar", true)) {
            bar = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
            updateBar();
            player.showBossBar(bar);
        }
        prompt();
        task = plugin.proxy().getScheduler().buildTask(plugin, this::tick).repeat(1, TimeUnit.SECONDS).schedule();
    }

    private void prompt() {
        String type = registered ? "login" : "register";
        plugin.messages().send(player, "auth." + type + "-prompt", "player", player.getUsername());
        plugin.messages().title(player, "titles." + type, 300, (timeout + 5) * 1000L, 300,
                "player", player.getUsername());
    }

    private void tick() {
        if (!player.isActive()) {
            stop();
            return;
        }
        elapsed++;
        int left = timeout - elapsed;
        if (left <= 0) {
            stop();
            player.disconnect(plugin.messages().get("auth.timeout", "time", timeout));
            return;
        }
        updateBar();
        plugin.messages().actionBar(player, "auth.actionbar-" + (registered ? "login" : "register"), "time", left);
        if (elapsed % reminder == 0) {
            plugin.messages().send(player, "auth." + (registered ? "login" : "register") + "-prompt",
                    "player", player.getUsername());
        }
    }

    private void updateBar() {
        if (bar == null) return;
        int left = Math.max(0, timeout - elapsed);
        bar.name(plugin.messages().get(registered ? "auth.bossbar-login" : "auth.bossbar-register", "time", left));
        bar.progress(Math.max(0f, Math.min(1f, left / (float) timeout)));
        bar.color(left <= 10 ? BossBar.Color.RED : left <= timeout / 2 ? BossBar.Color.YELLOW : BossBar.Color.GREEN);
    }

    void stop() {
        if (task != null) task.cancel();
        if (bar != null) player.hideBossBar(bar);
        player.clearTitle();
    }
}
