package dev.sev7ndev.proxycore.queue;

import dev.sev7ndev.proxycore.util.Lang;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.proxy.ConnectionRequestBuilder;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import dev.sev7ndev.proxycore.ProxyCore;
import dev.sev7ndev.proxycore.config.YamlConfig;
import dev.sev7ndev.proxycore.util.Text;
import net.kyori.adventure.text.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

public final class QueueManager {

    public static final class Entry {
        final UUID uuid;
        final String name;
        final int priority;
        final long joinedAt = System.currentTimeMillis();
        volatile boolean connecting;
        int failures;

        Entry(UUID uuid, String name, int priority) {
            this.uuid = uuid;
            this.name = name;
            this.priority = priority;
        }
    }

    public record CategoryStatus(String id, String display, int queued, int nodesOnline, int nodesTotal,
                                 int players, List<String> queuedNames) {
    }

    private final ProxyCore plugin;
    private final Map<String, QueueCategory> categories = new LinkedHashMap<>();
    private final Map<String, List<Entry>> queues = new HashMap<>();
    private final Map<String, Boolean> status = new ConcurrentHashMap<>();
    private final Map<String, Integer> reserved = new ConcurrentHashMap<>();
    private final Map<UUID, String> requeue = new ConcurrentHashMap<>();
    private final List<String> registeredAliases = new ArrayList<>();
    private ScheduledTask tickTask;
    private ScheduledTask pingTask;
    private long ticks;

    public QueueManager(ProxyCore plugin) {
        this.plugin = plugin;
    }

    private YamlConfig cfg() {
        return plugin.queueConfig();
    }

    // ================================================================== cykl życia

    public void start() {
        reload();
    }

    public synchronized void reload() {
        categories.clear();
        Map<String, Object> section = cfg().getSection("categories");
        for (Map.Entry<String, Object> e : section.entrySet()) {
            if (e.getValue() instanceof Map<?, ?>) {
                QueueCategory c = QueueCategory.from(e.getKey(), YamlConfig.toStringMap(e.getValue()));
                categories.put(c.id, c);
            }
        }
        for (String id : new ArrayList<>(queues.keySet())) {
            if (!categories.containsKey(id)) {
                for (Entry en : queues.remove(id)) {
                    plugin.proxy().getPlayer(en.uuid).ifPresent(p -> plugin.messages().send(p, "queue.removed-category"));
                }
            }
        }
        for (String id : categories.keySet()) queues.computeIfAbsent(id, k -> new ArrayList<>());

        if (tickTask != null) tickTask.cancel();
        if (pingTask != null) pingTask.cancel();
        long interval = Math.max(250, cfg().getLong("settings.interval-ms", 1000));
        long pingEvery = Math.max(1000, cfg().getLong("settings.status-check-ms", 3000));
        tickTask = plugin.proxy().getScheduler().buildTask(plugin, this::tick)
                .repeat(interval, TimeUnit.MILLISECONDS).schedule();
        pingTask = plugin.proxy().getScheduler().buildTask(plugin, this::pingAll)
                .repeat(pingEvery, TimeUnit.MILLISECONDS).schedule();
        pingAll();
        registerAliases();
    }

    public void stop() {
        if (tickTask != null) tickTask.cancel();
        if (pingTask != null) pingTask.cancel();
    }

    private void registerAliases() {
        CommandManager cm = plugin.proxy().getCommandManager();
        for (String alias : registeredAliases) cm.unregister(alias);
        registeredAliases.clear();
        for (QueueCategory c : categories.values()) {
            for (String alias : c.aliases) {
                if (registeredAliases.contains(alias) || cm.hasCommand(alias)) {
                    plugin.logger().warn(Lang.t("Alias /{} trybu {} koliduje z inną komendą — pomijam.", "Alias /{} of game mode {} clashes with another command — skipping."), alias, c.id);
                    continue;
                }
                String catId = c.id;
                cm.register(cm.metaBuilder(alias).plugin(plugin).build(), (SimpleCommand) inv -> {
                    if (inv.source() instanceof Player p) join(p, catId, true);
                    else plugin.messages().send(inv.source(), "general.only-players");
                });
                registeredAliases.add(alias);
            }
        }
    }

    // ================================================================== status serwerów

    private void pingAll() {
        for (RegisteredServer s : plugin.proxy().getAllServers()) {
            String name = s.getServerInfo().getName().toLowerCase(Locale.ROOT);
            s.ping().orTimeout(2500, TimeUnit.MILLISECONDS)
                    .whenComplete((ping, ex) -> status.put(name, ex == null));
        }
    }

    public Boolean isOnline(String server) {
        return status.get(server.toLowerCase(Locale.ROOT));
    }

    // ================================================================== API

    public String defaultCategory() {
        return cfg().getString("settings.default-category", "lobby").toLowerCase(Locale.ROOT);
    }

    public synchronized List<QueueCategory> categories() {
        return new ArrayList<>(categories.values());
    }

    public synchronized QueueCategory category(String id) {
        return id == null ? null : categories.get(id.toLowerCase(Locale.ROOT));
    }

    public synchronized QueueCategory categoryOfServer(String server) {
        for (QueueCategory c : categories.values()) if (c.hasNode(server)) return c;
        return null;
    }

    public synchronized String queueOf(UUID uuid) {
        for (Map.Entry<String, List<Entry>> e : queues.entrySet()) {
            for (Entry en : e.getValue()) if (en.uuid.equals(uuid)) return e.getKey();
        }
        return null;
    }

    public synchronized int position(UUID uuid) {
        for (List<Entry> q : queues.values()) {
            for (int i = 0; i < q.size(); i++) if (q.get(i).uuid.equals(uuid)) return i + 1;
        }
        return -1;
    }

    public synchronized List<CategoryStatus> statuses() {
        List<CategoryStatus> out = new ArrayList<>();
        for (QueueCategory c : categories.values()) {
            int online = 0, players = 0;
            for (QueueCategory.Node n : c.nodes) {
                if (Boolean.TRUE.equals(isOnline(n.server()))) online++;
                Optional<RegisteredServer> s = plugin.proxy().getServer(n.server());
                if (s.isPresent()) players += s.get().getPlayersConnected().size();
            }
            List<String> names = new ArrayList<>();
            for (Entry en : queues.getOrDefault(c.id, Collections.emptyList())) names.add(en.name);
            out.add(new CategoryStatus(c.id, Text.plain(Text.mm(c.displayName)), names.size(), online, c.nodes.size(), players, names));
        }
        return out;
    }

    public synchronized RegisteredServer directTarget(Player p, String categoryId) {
        if (cfg().getBoolean("settings.always-queue", false)) return null;
        QueueCategory c = category(categoryId);
        if (c == null || !c.enabled) return null;
        if (!c.permission.isBlank() && !p.hasPermission(c.permission)) return null;
        List<Entry> q = queues.get(c.id);
        if (q != null && !q.isEmpty()) return null;
        return pick(c);
    }

    public synchronized boolean join(Player p, String categoryId, boolean notifyAlready) {
        QueueCategory c = category(categoryId);
        if (c == null) {
            plugin.messages().send(p, "queue.unknown", "category", categoryId);
            return false;
        }
        String display = c.displayName;
        if (!c.enabled) {
            plugin.messages().send(p, "queue.disabled", "category", display);
            return false;
        }
        if (!c.permission.isBlank() && !p.hasPermission(c.permission)) {
            plugin.messages().send(p, "queue.no-permission", "category", display);
            return false;
        }
        Optional<ServerConnection> current = p.getCurrentServer();
        if (current.isPresent() && c.hasNode(current.get().getServerInfo().getName())) {
            plugin.messages().send(p, "queue.already-connected", "category", display);
            return false;
        }
        String existing = queueOf(p.getUniqueId());
        if (c.id.equals(existing)) {
            if (notifyAlready) {
                plugin.messages().send(p, "queue.already-in", "category", display, "position", position(p.getUniqueId()));
            }
            return true;
        }
        if (existing != null) removeSilently(p.getUniqueId());

        int prio = priority(p);
        Entry en = new Entry(p.getUniqueId(), p.getUsername(), prio);
        List<Entry> q = queues.computeIfAbsent(c.id, k -> new ArrayList<>());
        int idx = q.size();
        for (int i = 0; i < q.size(); i++) {
            if (q.get(i).priority < prio && !q.get(i).connecting) {
                idx = i;
                break;
            }
        }
        q.add(idx, en);
        plugin.messages().send(p, "queue.joined", "category", display, "position", idx + 1, "size", q.size());
        return true;
    }

    public synchronized boolean leave(Player p) {
        String cat = queueOf(p.getUniqueId());
        if (cat == null) {
            plugin.messages().send(p, "queue.not-in");
            return false;
        }
        removeSilently(p.getUniqueId());
        QueueCategory c = category(cat);
        plugin.messages().send(p, "queue.left", "category", c == null ? cat : c.displayName);
        return true;
    }

    public synchronized void removeSilently(UUID uuid) {
        for (List<Entry> q : queues.values()) q.removeIf(e -> e.uuid.equals(uuid));
    }

    private int priority(Player p) {
        if (p.hasPermission("proxycore.queue.bypass")) return Integer.MAX_VALUE;
        String prefix = cfg().getString("settings.priority-permission-prefix", "proxycore.queue.priority.");
        int best = 0;
        for (String lvl : cfg().getStringList("settings.priority-levels")) {
            try {
                int n = Integer.parseInt(lvl.trim());
                if (n > best && p.hasPermission(prefix + n)) best = n;
            } catch (NumberFormatException ignored) {
            }
        }
        return best;
    }

    private RegisteredServer pick(QueueCategory c) {
        List<RegisteredServer> candidates = new ArrayList<>();
        List<Integer> counts = new ArrayList<>();
        for (QueueCategory.Node n : c.nodes) {
            Optional<RegisteredServer> s = plugin.proxy().getServer(n.server());
            if (s.isEmpty() || !Boolean.TRUE.equals(isOnline(n.server()))) continue;
            int count = s.get().getPlayersConnected().size() + reserved.getOrDefault(n.server().toLowerCase(Locale.ROOT), 0);
            if (n.maxPlayers() > 0 && count >= n.maxPlayers()) continue;
            candidates.add(s.get());
            counts.add(count);
        }
        if (candidates.isEmpty()) return null;
        int best = 0;
        switch (c.strategy) {
            case "RANDOM" -> best = ThreadLocalRandom.current().nextInt(candidates.size());
            case "MOST_PLAYERS", "FILL" -> {
                for (int i = 1; i < counts.size(); i++) if (counts.get(i) > counts.get(best)) best = i;
            }
            case "FIRST_AVAILABLE", "FIRST" -> best = 0;
            default -> {
                for (int i = 1; i < counts.size(); i++) if (counts.get(i) < counts.get(best)) best = i;
            }
        }
        return candidates.get(best);
    }

    private boolean anyOnline(QueueCategory c) {
        for (QueueCategory.Node n : c.nodes) {
            if (plugin.proxy().getServer(n.server()).isPresent() && Boolean.TRUE.equals(isOnline(n.server()))) return true;
        }
        return false;
    }

    // ================================================================== tick

    private synchronized void tick() {
        ticks++;
        long interval = Math.max(250, cfg().getLong("settings.interval-ms", 1000));
        int perTick = Math.max(1, cfg().getInt("settings.send-per-tick", 3));
        long noticeEvery = Math.max(1, cfg().getLong("settings.no-servers-message-seconds", 5) * 1000 / interval);
        long titleEvery = Math.max(1, 2000 / interval);

        for (QueueCategory c : categories.values()) {
            List<Entry> q = queues.get(c.id);
            if (q == null || q.isEmpty()) continue;
            q.removeIf(en -> plugin.proxy().getPlayer(en.uuid).isEmpty());
            boolean any = anyOnline(c);
            int sent = 0;
            for (int i = 0; i < q.size(); i++) {
                Entry en = q.get(i);
                Optional<Player> op = plugin.proxy().getPlayer(en.uuid);
                if (op.isEmpty()) continue;
                Player p = op.get();
                if (any && !en.connecting && sent < perTick) {
                    RegisteredServer node = pick(c);
                    if (node != null) {
                        send(en, p, node);
                        sent++;
                    }
                }
                int pos = i + 1;
                if (!any) {
                    if (ticks % titleEvery == 0) {
                        plugin.messages().title(p, "titles.no-servers", 0, 2600, 400, "category", c.displayName, "id", c.id);
                    }
                    if (ticks % noticeEvery == 0) plugin.messages().send(p, "queue.no-servers", "category", c.displayName, "id", c.id);
                    plugin.messages().actionBar(p, "queue.actionbar-waiting", "category", c.displayName, "position", pos, "size", q.size());
                } else if (en.connecting) {
                    plugin.messages().actionBar(p, "queue.actionbar-connecting", "category", c.displayName);
                } else if (pos <= perTick) {
                    plugin.messages().actionBar(p, "queue.actionbar-next", "category", c.displayName, "position", pos, "size", q.size());
                } else {
                    plugin.messages().actionBar(p, "queue.actionbar", "category", c.displayName, "position", pos, "size", q.size());
                }
            }
        }
    }

    private void send(Entry en, Player p, RegisteredServer node) {
        en.connecting = true;
        String key = node.getServerInfo().getName().toLowerCase(Locale.ROOT);
        reserved.merge(key, 1, Integer::sum);
        p.createConnectionRequest(node).connect().whenComplete((res, ex) -> {
            reserved.computeIfPresent(key, (k, v) -> v <= 1 ? null : v - 1);
            synchronized (QueueManager.this) {
                if (ex == null && (res.isSuccessful() || res.getStatus() == ConnectionRequestBuilder.Status.ALREADY_CONNECTED)) {
                    removeSilently(en.uuid);
                    p.clearTitle();
                    return;
                }
                en.connecting = false;
                en.failures++;
                if (ex != null) status.put(key, false);
                Component reason = ex != null
                        ? Component.text(String.valueOf(ex.getMessage()))
                        : res.getReasonComponent().orElse(Component.text(res.getStatus().name()));
                plugin.messages().send(p, "queue.connect-failed",
                        "server", node.getServerInfo().getName(), "reason", Text.serialize(reason));
            }
        });
    }

    // ================================================================== eventy

    public void handlePostConnect(Player p, boolean onLimbo) {
        if (onLimbo) {
            String target = requeue.remove(p.getUniqueId());
            if (target != null) join(p, target, false);
        } else {
            removeSilently(p.getUniqueId());
            requeue.remove(p.getUniqueId());
        }
    }

    @Subscribe
    public void onKick(KickedFromServerEvent e) {
        Player p = e.getPlayer();
        if (!plugin.auth().isAuthenticated(p) || e.kickedDuringServerConnect()) return;
        if (!cfg().getBoolean("settings.return-to-limbo-on-kick", true)) return;
        Optional<RegisteredServer> limbo = plugin.auth().limbo();
        RegisteredServer from = e.getServer();
        if (limbo.isEmpty() || plugin.auth().isLimbo(from)) return;
        QueueCategory c = categoryOfServer(from.getServerInfo().getName());
        String target = c != null && !c.fallback.isBlank() ? c.fallback : (c != null ? c.id : defaultCategory());
        requeue.put(p.getUniqueId(), target);
        Component reason = e.getServerKickReason().orElse(Component.text("—"));
        e.setResult(KickedFromServerEvent.RedirectPlayer.create(limbo.get(),
                plugin.messages().get("queue.kicked", "server", from.getServerInfo().getName(), "reason", Text.serialize(reason))));
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent e) {
        removeSilently(e.getPlayer().getUniqueId());
        requeue.remove(e.getPlayer().getUniqueId());
    }
}
