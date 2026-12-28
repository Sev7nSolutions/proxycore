package dev.sev7ndev.proxycore.guard;

import dev.sev7ndev.proxycore.util.Lang;

import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.proxy.Player;
import dev.sev7ndev.proxycore.ProxyCore;
import dev.sev7ndev.proxycore.util.Text;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public final class AccessGuard {

    private final ProxyCore plugin;

    public AccessGuard(ProxyCore plugin) {
        this.plugin = plugin;
    }

    public void reload() {
        if (plugin.whitelistConfig().getBoolean("enabled", false)
                && plugin.whitelistConfig().getBoolean("kick-unlisted-on-enable", true)) {
            for (Player p : plugin.proxy().getAllPlayers()) {
                if (!whitelistAllows(p)) {
                    p.disconnect(Text.mm(plugin.whitelistConfig().getString("kick-message", Lang.t("<red>Brak na whiteliście", "<red>You are not on the whitelist")),
                            "player", p.getUsername()));
                }
            }
        }
        if (plugin.config().getBoolean("maintenance.enabled", false)) {
            for (Player p : plugin.proxy().getAllPlayers()) {
                if (!maintenanceAllows(p)) {
                    p.disconnect(Text.mm(plugin.config().getString("maintenance.kick-message", Lang.t("<red>Przerwa techniczna", "<red>Maintenance in progress"))));
                }
            }
        }
    }

    public boolean whitelistAllows(Player p) {
        var c = plugin.whitelistConfig();
        if (!c.getBoolean("enabled", false)) return true;
        String perm = c.getString("bypass-permission", "");
        if (!perm.isBlank() && p.hasPermission(perm)) return true;
        return isWhitelisted(p.getUsername());
    }

    public boolean maintenanceAllows(Player p) {
        var c = plugin.config();
        if (!c.getBoolean("maintenance.enabled", false)) return true;
        String perm = c.getString("maintenance.bypass-permission", "");
        if (!perm.isBlank() && p.hasPermission(perm)) return true;
        for (String n : c.getStringList("maintenance.allowed-players")) if (n.equalsIgnoreCase(p.getUsername())) return true;
        return false;
    }

    public boolean isWhitelisted(String name) {
        for (String n : plugin.whitelistConfig().getStringList("players")) if (n.equalsIgnoreCase(name)) return true;
        return false;
    }

    public synchronized boolean addToWhitelist(String name) throws IOException {
        if (isWhitelisted(name)) return false;
        List<String> list = new ArrayList<>(plugin.whitelistConfig().getStringList("players"));
        list.add(name);
        plugin.whitelistConfig().set("players", list);
        plugin.whitelistConfig().save();
        return true;
    }

    public synchronized boolean removeFromWhitelist(String name) throws IOException {
        List<String> list = new ArrayList<>(plugin.whitelistConfig().getStringList("players"));
        boolean removed = list.removeIf(n -> n.equalsIgnoreCase(name));
        if (removed) {
            plugin.whitelistConfig().set("players", list);
            plugin.whitelistConfig().save();
        }
        return removed;
    }

    @Subscribe(priority = Short.MAX_VALUE)
    public void onLogin(LoginEvent e) {
        if (!e.getResult().isAllowed()) return;
        Player p = e.getPlayer();
        if (!maintenanceAllows(p)) {
            e.setResult(ResultedEvent.ComponentResult.denied(
                    Text.mm(plugin.config().getString("maintenance.kick-message", Lang.t("<red>Przerwa techniczna", "<red>Maintenance in progress")), "player", p.getUsername())));
            return;
        }
        if (!whitelistAllows(p)) {
            e.setResult(ResultedEvent.ComponentResult.denied(
                    Text.mm(plugin.whitelistConfig().getString("kick-message", Lang.t("<red>Brak na whiteliście", "<red>You are not on the whitelist")),
                            "player", p.getUsername())));
        }
    }
}
