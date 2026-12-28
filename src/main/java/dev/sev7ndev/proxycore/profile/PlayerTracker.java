package dev.sev7ndev.proxycore.profile;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.proxy.Player;
import dev.sev7ndev.proxycore.ProxyCore;
import dev.sev7ndev.proxycore.auth.Account;
import dev.sev7ndev.proxycore.util.Versions;

import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class PlayerTracker {

    private static final int IP_HISTORY = 15;

    private final ProxyCore plugin;
    private final Map<UUID, Long> sessionStart = new ConcurrentHashMap<>();

    public PlayerTracker(ProxyCore plugin) {
        this.plugin = plugin;
    }

    public long sessionStart(UUID id) {
        return sessionStart.getOrDefault(id, 0L);
    }

    private static String ip(Player p) {
        return p.getRemoteAddress().getAddress() == null
                ? p.getRemoteAddress().getHostString()
                : p.getRemoteAddress().getAddress().getHostAddress();
    }

    // Po AuthManager (który tworzy konta premium przy wejściu).
    @Subscribe(priority = -50)
    public void onPostLogin(PostLoginEvent e) {
        Player p = e.getPlayer();
        sessionStart.put(p.getUniqueId(), System.currentTimeMillis());
        Account acc = plugin.accounts().get(p.getUsername());
        if (acc == null) return;
        acc.joins++;
        acc.lastVersion = Versions.name(p.getProtocolVersion());
        addIp(acc, ip(p));
        plugin.accounts().put(acc);
    }

    @Subscribe
    public void onServer(ServerConnectedEvent e) {
        Account acc = plugin.accounts().get(e.getPlayer().getUsername());
        if (acc == null) return;
        acc.lastServer = e.getServer().getServerInfo().getName();
    }

    @Subscribe(priority = -50)
    public void onDisconnect(DisconnectEvent e) {
        Player p = e.getPlayer();
        Long start = sessionStart.remove(p.getUniqueId());
        Account acc = plugin.accounts().get(p.getUsername());
        if (acc == null) return;
        long now = System.currentTimeMillis();
        if (start != null) acc.playtime += Math.max(0, now - start);
        acc.lastQuit = now;
        if (p.getClientBrand() != null) acc.lastClient = p.getClientBrand();
        addIp(acc, ip(p));
        plugin.accounts().put(acc);
    }

    public void onRegistered(Player p) {
        Account acc = plugin.accounts().get(p.getUsername());
        if (acc == null) return;
        if (acc.joins == 0) acc.joins = 1;
        acc.lastVersion = Versions.name(p.getProtocolVersion());
        addIp(acc, ip(p));
    }

    private static void addIp(Account acc, String ip) {
        if (ip == null) return;
        if (acc.ipHistory == null) acc.ipHistory = new ArrayList<>();
        acc.ipHistory.remove(ip);
        acc.ipHistory.add(0, ip);
        while (acc.ipHistory.size() > IP_HISTORY) acc.ipHistory.remove(acc.ipHistory.size() - 1);
    }
}
