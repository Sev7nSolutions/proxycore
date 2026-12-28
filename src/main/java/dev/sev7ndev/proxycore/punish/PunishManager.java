package dev.sev7ndev.proxycore.punish;

import dev.sev7ndev.proxycore.util.Lang;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.proxy.Player;
import dev.sev7ndev.proxycore.ProxyCore;
import dev.sev7ndev.proxycore.auth.Account;
import dev.sev7ndev.proxycore.util.Durations;
import net.kyori.adventure.text.Component;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class PunishManager {

    private static final Type LIST_TYPE = new TypeToken<List<Punishment>>() {}.getType();

    private final ProxyCore plugin;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final List<Punishment> all = new ArrayList<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "MineVelocity-Punish");
        t.setDaemon(true);
        return t;
    });
    private int nextId = 1;

    public PunishManager(ProxyCore plugin) {
        this.plugin = plugin;
    }

    private Path file() {
        return plugin.dataDir().resolve("data").resolve("punishments.json");
    }

    // ================================================================== zapis

    public synchronized void load() {
        all.clear();
        Path f = file();
        if (!Files.exists(f)) return;
        try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            List<Punishment> list = gson.fromJson(r, LIST_TYPE);
            if (list != null) all.addAll(list);
            for (Punishment p : all) nextId = Math.max(nextId, p.id + 1);
            plugin.logger().info(Lang.t("Wczytano {} kar.", "Loaded {} punishments."), all.size());
        } catch (Exception e) {
            plugin.logger().error(Lang.t("Nie udało się wczytać {}", "Could not load {}"), f, e);
        }
    }

    private void save() {
        List<Punishment> copy;
        synchronized (this) {
            copy = new ArrayList<>(all);
        }
        if (io.isShutdown()) return;
        io.execute(() -> write(copy));
    }

    private void write(List<Punishment> copy) {
        try {
            Files.createDirectories(file().getParent());
            Path tmp = file().resolveSibling("punishments.json.tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                gson.toJson(copy, LIST_TYPE, w);
            }
            try {
                Files.move(tmp, file(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(tmp, file(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            plugin.logger().error(Lang.t("Nie udało się zapisać kar", "Could not save punishments"), e);
        }
    }

    public void close() {
        io.shutdown();
        try {
            io.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        synchronized (this) {
            write(new ArrayList<>(all));
        }
    }

    // ================================================================== zapytania

    public synchronized Optional<Punishment> activeBan(String name, String ip) {
        for (int i = all.size() - 1; i >= 0; i--) {
            Punishment p = all.get(i);
            if (p.type != Punishment.Type.BAN || !p.isActive()) continue;
            if (p.ip != null && p.ip.equals(ip)) return Optional.of(p);
            if (p.ip == null && p.target != null && name != null && p.target.equalsIgnoreCase(name)) return Optional.of(p);
        }
        return Optional.empty();
    }

    public synchronized Optional<Punishment> activeMute(String name) {
        for (int i = all.size() - 1; i >= 0; i--) {
            Punishment p = all.get(i);
            if (p.type == Punishment.Type.MUTE && p.isActive() && p.target != null && p.target.equalsIgnoreCase(name)) {
                return Optional.of(p);
            }
        }
        return Optional.empty();
    }

    public synchronized List<Punishment> history(String name) {
        List<Punishment> out = new ArrayList<>();
        for (Punishment p : all) {
            if (p.target != null && p.target.equalsIgnoreCase(name)) out.add(p);
        }
        out.sort(Comparator.comparingInt((Punishment p) -> p.id).reversed());
        return out;
    }

    public synchronized List<Punishment> search(String query, boolean onlyActive, String type, int limit) {
        String q = query == null ? "" : query.toLowerCase(Locale.ROOT).trim();
        List<Punishment> out = new ArrayList<>();
        for (int i = all.size() - 1; i >= 0 && out.size() < limit; i--) {
            Punishment p = all.get(i);
            if (onlyActive && !p.isActive()) continue;
            if (type != null && !type.isBlank() && !p.type.name().equalsIgnoreCase(type)) continue;
            if (!q.isEmpty()) {
                String hay = (p.target + " " + p.ip + " " + p.reason + " " + p.operator).toLowerCase(Locale.ROOT);
                if (!hay.contains(q)) continue;
            }
            out.add(p);
        }
        return out;
    }

    public synchronized int activeCount(Punishment.Type type) {
        int n = 0;
        for (Punishment p : all) if (p.type == type && p.isActive()) n++;
        return n;
    }

    // ================================================================== akcje

    private synchronized Punishment create(Punishment.Type type, String target, String ip, long durationMs,
                                           String reason, String operator) {
        Punishment p = new Punishment();
        p.id = nextId++;
        p.type = type;
        p.target = target;
        p.ip = ip;
        p.reason = reason == null || reason.isBlank()
                ? plugin.punishConfig().getString("default-reason", Lang.t("Złamanie regulaminu", "Breaking the rules")) : reason;
        p.operator = operator;
        p.created = System.currentTimeMillis();
        p.expires = durationMs > 0 ? p.created + durationMs : 0;
        all.add(p);
        return p;
    }

    public Punishment ban(String target, long durationMs, String reason, String operator) {
        Punishment p = create(Punishment.Type.BAN, target, null, durationMs, reason, operator);
        save();
        plugin.proxy().getPlayer(target).ifPresent(pl -> pl.disconnect(banScreen(p)));
        announce(p);
        return p;
    }

    public Punishment banIp(String ip, String targetName, long durationMs, String reason, String operator) {
        Punishment p = create(Punishment.Type.BAN, targetName, ip, durationMs, reason, operator);
        save();
        for (Player pl : plugin.proxy().getAllPlayers()) {
            if (ip.equals(ip(pl.getRemoteAddress()))) pl.disconnect(banScreen(p));
        }
        announce(p);
        return p;
    }

    public Punishment mute(String target, long durationMs, String reason, String operator) {
        Punishment p = create(Punishment.Type.MUTE, target, null, durationMs, reason, operator);
        save();
        plugin.proxy().getPlayer(target).ifPresent(pl -> plugin.messages().send(pl, "punish.muted-notice",
                "reason", p.reason, "operator", p.operator, "expires", expiresText(p)));
        announce(p);
        return p;
    }

    public Punishment kick(Player target, String reason, String operator) {
        Punishment p = create(Punishment.Type.KICK, target.getUsername(), null, 0, reason, operator);
        save();
        target.disconnect(plugin.messages().get("punish.kick-screen", "reason", p.reason, "operator", p.operator));
        announce(p);
        return p;
    }

    public int unban(String nameOrIp, String operator) {
        int n = revokeWhere(p -> p.type == Punishment.Type.BAN
                && ((p.ip != null && p.ip.equals(nameOrIp)) || (p.target != null && p.target.equalsIgnoreCase(nameOrIp))), operator);
        if (n > 0) save();
        return n;
    }

    public int unmute(String name, String operator) {
        int n = revokeWhere(p -> p.type == Punishment.Type.MUTE && p.target != null && p.target.equalsIgnoreCase(name), operator);
        if (n > 0) {
            save();
            plugin.proxy().getPlayer(name).ifPresent(pl -> plugin.messages().send(pl, "punish.unmuted-notice"));
        }
        return n;
    }

    public boolean revoke(int id, String operator) {
        boolean ok = revokeWhere(p -> p.id == id, operator) > 0;
        if (ok) save();
        return ok;
    }

    private synchronized int revokeWhere(java.util.function.Predicate<Punishment> filter, String operator) {
        int n = 0;
        long now = System.currentTimeMillis();
        for (Punishment p : all) {
            if (p.isActive() && filter.test(p)) {
                p.revoked = true;
                p.revokedBy = operator;
                p.revokedAt = now;
                n++;
            }
        }
        return n;
    }

    public String resolveIp(String nameOrIp) {
        if (nameOrIp.matches("^[0-9a-fA-F:.]+$") && (nameOrIp.contains(".") || nameOrIp.contains(":"))) return nameOrIp;
        Optional<Player> online = plugin.proxy().getPlayer(nameOrIp);
        if (online.isPresent()) return ip(online.get().getRemoteAddress());
        Account acc = plugin.accounts().get(nameOrIp);
        return acc == null ? null : acc.lastIp;
    }

    // ================================================================== teksty

    public String expiresText(Punishment p) {
        if (p.isPermanent()) return plugin.messages().raw("punish.permanent");
        long left = p.expires - System.currentTimeMillis();
        return new SimpleDateFormat("dd.MM.yyyy HH:mm").format(new Date(p.expires))
                + " (" + Durations.format(Math.max(0, left)) + ")";
    }

    public Component banScreen(Punishment p) {
        return plugin.messages().get(p.isPermanent() ? "punish.ban-screen" : "punish.tempban-screen",
                "reason", p.reason, "operator", p.operator, "expires", expiresText(p), "id", p.id);
    }

    private void announce(Punishment p) {
        String key = switch (p.type) {
            case BAN -> p.ip != null ? "punish.announce-ipban" : (p.isPermanent() ? "punish.announce-ban" : "punish.announce-tempban");
            case MUTE -> "punish.announce-mute";
            case KICK -> "punish.announce-kick";
        };
        Component msg = plugin.messages().get(key, "player", p.target == null ? "?" : p.target,
                "reason", p.reason, "operator", p.operator,
                "time", p.isPermanent() ? plugin.messages().raw("punish.permanent") : Durations.format(p.expires - p.created));
        boolean everyone = plugin.punishConfig().getBoolean("broadcast", true);
        String perm = plugin.punishConfig().getString("notify-permission", "proxycore.punish.notify");
        for (Player pl : plugin.proxy().getAllPlayers()) {
            if (everyone || pl.hasPermission(perm)) pl.sendMessage(msg);
        }
        plugin.logger().info(Lang.t("[Kary] #{} {} {} — {} (nałożył {})", "[Punish] #{} {} {} — {} (by {})"), p.id, p.type,
                p.target != null ? p.target : p.ip, p.reason, p.operator);
    }

    private static String ip(InetSocketAddress a) {
        return a.getAddress() == null ? a.getHostString() : a.getAddress().getHostAddress();
    }

    public static String operatorName(CommandSource src) {
        return src instanceof Player p ? p.getUsername() : "Konsola";
    }

    // ================================================================== eventy

    @Subscribe(priority = Short.MAX_VALUE - 10)
    public void onPreLogin(PreLoginEvent e) {
        if (!e.getResult().isAllowed()) return;
        activeBan(e.getUsername(), ip(e.getConnection().getRemoteAddress()))
                .ifPresent(p -> e.setResult(PreLoginEvent.PreLoginComponentResult.denied(banScreen(p))));
    }

    @Subscribe(priority = Short.MAX_VALUE - 10)
    public void onChat(PlayerChatEvent e) {
        if (!e.getResult().isAllowed()) return;
        activeMute(e.getPlayer().getUsername()).ifPresent(p -> {
            e.setResult(PlayerChatEvent.ChatResult.denied());
            plugin.messages().send(e.getPlayer(), "punish.muted-chat",
                    "reason", p.reason, "expires", expiresText(p));
        });
    }

    @Subscribe(priority = Short.MAX_VALUE - 10)
    public void onCommand(CommandExecuteEvent e) {
        if (!(e.getCommandSource() instanceof Player player) || !e.getResult().isAllowed()) return;
        String label = e.getCommand().trim().split(" ", 2)[0].toLowerCase(Locale.ROOT);
        int colon = label.indexOf(':');
        if (colon >= 0) label = label.substring(colon + 1);
        boolean blockedCmd = false;
        for (String c : plugin.punishConfig().getStringList("mute-blocked-commands")) {
            if (c.equalsIgnoreCase(label)) {
                blockedCmd = true;
                break;
            }
        }
        if (!blockedCmd) return;
        String finalLabel = label;
        activeMute(player.getUsername()).ifPresent(p -> {
            e.setResult(CommandExecuteEvent.CommandResult.denied());
            plugin.messages().send(player, "punish.muted-command", "command", finalLabel,
                    "reason", p.reason, "expires", expiresText(p));
        });
    }
}
