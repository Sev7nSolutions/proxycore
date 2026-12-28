package dev.sev7ndev.proxycore.antibot;

import dev.sev7ndev.proxycore.util.Lang;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.scheduler.ScheduledTask;
import dev.sev7ndev.proxycore.ProxyCore;
import dev.sev7ndev.proxycore.config.YamlConfig;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public final class AntiBot {

    private static final Type VERIFIED_TYPE = new TypeToken<Map<String, Long>>() {}.getType();

    private record VpnResult(boolean bad, String reason, long until) {
    }

    private static final class Captcha {
        final String code;
        final Runnable onPass;
        final long deadline;
        final long started = System.currentTimeMillis();
        int attempts;
        ScheduledTask task;
        boolean firstJoin;

        Captcha(String code, Runnable onPass, long deadline) {
            this.code = code;
            this.onPass = onPass;
            this.deadline = deadline;
        }
    }

    private final ProxyCore plugin;
    private final Gson gson = new Gson();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    private final Map<String, Long> blocked = new ConcurrentHashMap<>();
    private final Map<String, String> blockedReason = new ConcurrentHashMap<>();
    private final Map<String, Long> pings = new ConcurrentHashMap<>();
    private final Map<String, Long> verified = new ConcurrentHashMap<>();
    private final Map<String, VpnResult> vpnCache = new ConcurrentHashMap<>();
    private final Map<String, Deque<Long>> connections = new ConcurrentHashMap<>();
    private final Map<UUID, Captcha> captchas = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> reasons = new ConcurrentHashMap<>();
    private final Deque<long[]> history = new ArrayDeque<>();

    private final AtomicLong totalBlocked = new AtomicLong();
    private final AtomicLong totalConnections = new AtomicLong();
    private volatile long second = System.currentTimeMillis() / 1000;
    private final AtomicLong secondCount = new AtomicLong();
    private volatile long lastCps;
    private volatile long peakCps;
    private volatile long attackUntil;
    private volatile boolean manualAttack;
    private volatile boolean verifiedDirty;
    private volatile List<Pattern> namePatterns = List.of();
    private ScheduledTask ticker;
    private long ticks;

    public AntiBot(ProxyCore plugin) {
        this.plugin = plugin;
    }

    private YamlConfig cfg() {
        return plugin.antibotConfig();
    }

    private Path verifiedFile() {
        return plugin.dataDir().resolve("data").resolve("antibot-verified.json");
    }

    // ================================================================== cykl życia

    public void start() {
        loadVerified();
        reload();
        ticker = plugin.proxy().getScheduler().buildTask(plugin, this::tick).repeat(1, TimeUnit.SECONDS).schedule();
    }

    public void stop() {
        if (ticker != null) ticker.cancel();
        saveVerified();
    }

    public void reload() {
        List<Pattern> list = new ArrayList<>();
        for (String p : cfg().getStringList("names.blocked-patterns")) {
            try {
                list.add(Pattern.compile(p));
            } catch (PatternSyntaxException e) {
                plugin.logger().warn(Lang.t("Antybot: nieprawidłowy wzorzec nicku '{}': {}", "Antibot: invalid nickname pattern '{}': {}"), p, e.getDescription());
            }
        }
        namePatterns = list;
    }

    private void tick() {
        rollSecond(System.currentTimeMillis() / 1000);
        ticks++;
        long now = System.currentTimeMillis();
        synchronized (history) {
            history.addLast(new long[]{now, lastCps, attack() ? 1 : 0});
            while (history.size() > 120) history.removeFirst();
        }
        if (ticks % 30 == 0) {
            blocked.entrySet().removeIf(e -> e.getValue() < now);
            blockedReason.keySet().removeIf(ip -> !blocked.containsKey(ip));
            long pingTtl = cfg().getLong("ping-check.valid-seconds", 120) * 1000L;
            pings.entrySet().removeIf(e -> e.getValue() + pingTtl < now);
            vpnCache.entrySet().removeIf(e -> e.getValue().until < now);
            verified.entrySet().removeIf(e -> e.getValue() < now);
            connections.entrySet().removeIf(e -> {
                synchronized (e.getValue()) {
                    return e.getValue().isEmpty() || e.getValue().peekLast() + 60_000 < now;
                }
            });
        }
        if (verifiedDirty && ticks % 15 == 0) saveVerified();
        for (Map.Entry<UUID, Captcha> e : captchas.entrySet()) {
            if (e.getValue().deadline < now) {
                captchas.remove(e.getKey());
                plugin.proxy().getPlayer(e.getKey()).ifPresent(p ->
                        p.disconnect(plugin.messages().get("antibot.captcha-timeout")));
            }
        }
    }

    private void rollSecond(long nowSec) {
        if (nowSec != second) {
            synchronized (this) {
                if (nowSec != second) {
                    lastCps = nowSec - second == 1 ? secondCount.get() : 0;
                    peakCps = Math.max(peakCps, lastCps);
                    secondCount.set(0);
                    second = nowSec;
                }
            }
        }
    }

    // ================================================================== stan

    public boolean enabled() {
        return cfg().getBoolean("enabled", true);
    }

    public boolean attack() {
        return manualAttack || System.currentTimeMillis() < attackUntil;
    }

    private boolean active(String path) {
        String mode = cfg().getString(path, "ATTACK").toUpperCase(Locale.ROOT);
        return switch (mode) {
            case "ALWAYS", "ZAWSZE" -> true;
            case "OFF", "NIGDY" -> false;
            default -> attack();
        };
    }

    private boolean ipWhitelisted(String ip) {
        for (String w : cfg().getStringList("whitelist-ips")) if (w.equals(ip)) return true;
        return false;
    }

    private void block(String ip, String reason) {
        long secs = cfg().getLong("connections.block-seconds", 300);
        if (secs > 0) {
            blocked.put(ip, System.currentTimeMillis() + secs * 1000L);
            blockedReason.put(ip, reason);
        }
    }

    private void count(String reason) {
        totalBlocked.incrementAndGet();
        reasons.computeIfAbsent(reason, k -> new AtomicLong()).incrementAndGet();
    }

    private static String ip(InetSocketAddress a) {
        return a.getAddress() == null ? a.getHostString() : a.getAddress().getHostAddress();
    }

    // ================================================================== eventy

    @Subscribe
    public void onPing(ProxyPingEvent e) {
        pings.put(ip(e.getConnection().getRemoteAddress()), System.currentTimeMillis());
    }

    @Subscribe(priority = Short.MAX_VALUE)
    public EventTask onPreLogin(PreLoginEvent e) {
        if (!enabled() || !e.getResult().isAllowed()) return null;
        String ip = ip(e.getConnection().getRemoteAddress());
        long now = System.currentTimeMillis();

        totalConnections.incrementAndGet();
        rollSecond(now / 1000);
        long cps = secondCount.incrementAndGet();
        int threshold = cfg().getInt("attack-mode.joins-per-second", 15);
        if (threshold > 0 && cps >= threshold) {
            boolean wasAttack = attack();
            attackUntil = now + cfg().getLong("attack-mode.duration-seconds", 60) * 1000L;
            if (!wasAttack) {
                plugin.logger().warn(Lang.t("Antybot: wykryto atak ({} połączeń/s) — włączam tryb ataku.", "Antibot: attack detected ({} connections/s) — turning on attack mode."), cps);
                notifyStaff("antibot.staff-attack", "cps", cps);
            }
        }
        if (ipWhitelisted(ip)) return null;

        Long until = blocked.get(ip);
        if (until != null && until > now) {
            count("ip-zablokowane");
            deny(e, "antibot.kick-blocked", "time", (until - now) / 1000 + 1);
            return null;
        }

        int perMinute = cfg().getInt("connections.per-ip-per-minute", 6);
        if (perMinute > 0) {
            Deque<Long> d = connections.computeIfAbsent(ip, k -> new ArrayDeque<>());
            int size;
            synchronized (d) {
                d.addLast(now);
                while (!d.isEmpty() && d.peekFirst() + 60_000 < now) d.removeFirst();
                size = d.size();
            }
            if (size > perMinute) {
                block(ip, Lang.t("za dużo połączeń", "too many connections"));
                count("limit-ip");
                deny(e, "antibot.kick-rate");
                return null;
            }
        }

        String name = e.getUsername();
        for (Pattern p : namePatterns) {
            if (p.matcher(name).matches()) {
                count("nick");
                deny(e, "antibot.kick-name");
                return null;
            }
        }

        if (active("ping-check.mode") && !verified.containsKey(ip)) {
            Long ping = pings.get(ip);
            long ttl = cfg().getLong("ping-check.valid-seconds", 120) * 1000L;
            if (ping == null || ping + ttl < now) {
                count("brak-pingu");
                deny(e, "antibot.kick-ping");
                return null;
            }
        }

        if (cfg().getBoolean("vpn.enabled", false) && active("vpn.mode") && !verified.containsKey(ip)) {
            VpnResult cached = vpnCache.get(ip);
            if (cached != null && cached.until > now) {
                if (cached.bad) {
                    count("vpn");
                    deny(e, "antibot.kick-vpn");
                }
                return null;
            }
            return EventTask.async(() -> {
                VpnResult r = checkVpn(ip);
                if (r != null && r.bad && e.getResult().isAllowed()) {
                    count("vpn");
                    deny(e, "antibot.kick-vpn");
                }
            });
        }
        return null;
    }

    private void deny(PreLoginEvent e, String key, Object... kv) {
        e.setResult(PreLoginEvent.PreLoginComponentResult.denied(plugin.messages().get(key, kv)));
    }

    @Subscribe(priority = Short.MAX_VALUE)
    public void onLogin(LoginEvent e) {
        if (!enabled() || !e.getResult().isAllowed()) return;
        Player p = e.getPlayer();
        String ip = ip(p.getRemoteAddress());
        if (ipWhitelisted(ip) || p.hasPermission("proxycore.antibot.bypass")) return;
        int max = cfg().getInt("connections.max-online-per-ip", 3);
        if (max <= 0) return;
        int online = 0;
        for (Player o : plugin.proxy().getAllPlayers()) {
            if (o != p && ip(o.getRemoteAddress()).equals(ip)) online++;
        }
        if (online >= max) {
            count("online-ip");
            e.setResult(ResultedEvent.ComponentResult.denied(plugin.messages().get("antibot.kick-online", "max", max)));
        }
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent e) {
        captchas.remove(e.getPlayer().getUniqueId());
    }

    // ================================================================== VPN

    private VpnResult checkVpn(String ip) {
        String provider = cfg().getString("vpn.provider", "PROXYCHECK").toUpperCase(Locale.ROOT);
        String key = cfg().getString("vpn.api-key", "");
        boolean blockHosting = cfg().getBoolean("vpn.block-hosting", true);
        long ttl = cfg().getLong("vpn.cache-hours", 24) * 3_600_000L;
        try {
            URI uri = switch (provider) {
                case "IPAPI", "IP-API" -> URI.create("http://ip-api.com/json/" + ip + "?fields=status,proxy,hosting");
                default -> URI.create("https://proxycheck.io/v2/" + ip + "?vpn=1&risk=1"
                        + (key.isBlank() ? "" : "&key=" + key));
            };
            HttpRequest req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(3))
                    .header("User-Agent", "MineVelocity/1.0").GET().build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) return null;
            JsonElement root = JsonParser.parseString(res.body());
            if (!root.isJsonObject()) return null;
            JsonObject o = root.getAsJsonObject();
            boolean bad;
            String reason;
            if (provider.startsWith("IP")) {
                if (!"success".equals(o.has("status") ? o.get("status").getAsString() : "")) return null;
                boolean proxy = o.has("proxy") && o.get("proxy").getAsBoolean();
                boolean hosting = o.has("hosting") && o.get("hosting").getAsBoolean();
                bad = proxy || (blockHosting && hosting);
                reason = proxy ? "proxy" : hosting ? "hosting" : "ok";
            } else {
                if (!o.has(ip) || !o.get(ip).isJsonObject()) return null;
                JsonObject d = o.getAsJsonObject(ip);
                String proxy = d.has("proxy") ? d.get("proxy").getAsString() : "no";
                String type = d.has("type") ? d.get("type").getAsString() : "";
                bad = "yes".equalsIgnoreCase(proxy) && (blockHosting || !"Hosting".equalsIgnoreCase(type));
                reason = type.isBlank() ? proxy : type;
            }
            VpnResult r = new VpnResult(bad, reason, System.currentTimeMillis() + ttl);
            vpnCache.put(ip, r);
            return r;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception ex) {
            return null;
        }
    }

    // ================================================================== captcha

    public boolean requireCaptcha(Player p, Runnable onPass) {
        if (!enabled() || !active("captcha.mode")) return false;
        if (p.isOnlineMode() && cfg().getBoolean("captcha.skip-premium", true)) return false;
        if (p.hasPermission("proxycore.antibot.bypass")) return false;
        String ip = ip(p.getRemoteAddress());
        if (ipWhitelisted(ip)) return false;
        Long v = verified.get(ip);
        if (v != null && v > System.currentTimeMillis()) return false;

        if ("AUTO".equalsIgnoreCase(cfg().getString("captcha.type", "AUTO"))) {
            startAutoVerification(p, onPass);
            return true;
        }

        String code = String.valueOf(1000 + ThreadLocalRandom.current().nextInt(9000));
        long timeout = cfg().getLong("captcha.timeout-seconds", 45) * 1000L;
        captchas.put(p.getUniqueId(), new Captcha(code, onPass, System.currentTimeMillis() + timeout));
        plugin.messages().send(p, "antibot.captcha-prompt", "code", code);
        p.showTitle(Title.title(plugin.messages().get("antibot.captcha-title", "code", code),
                plugin.messages().get("antibot.captcha-subtitle", "code", code),
                Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(timeout), Duration.ofMillis(200))));
        return true;
    }

    public boolean requireJoinCaptcha(Player p, Runnable onPass) {
        var lc = plugin.limboConfig();
        if (!lc.getBoolean("first-join-captcha.enabled", true)) return false;
        if (p.isOnlineMode() || p.hasPermission("proxycore.antibot.bypass")) return false;
        String code = String.valueOf(1000 + ThreadLocalRandom.current().nextInt(9000));
        long timeout = Math.max(15, lc.getLong("first-join-captcha.timeout-seconds", 60)) * 1000L;
        Captcha c = new Captcha(code, onPass, System.currentTimeMillis() + timeout);
        c.firstJoin = true;
        captchas.put(p.getUniqueId(), c);
        plugin.messages().send(p, "antibot.captcha-prompt", "code", code);
        p.showTitle(Title.title(plugin.messages().get("antibot.captcha-title", "code", code),
                plugin.messages().get("antibot.captcha-subtitle", "code", code),
                Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(timeout), Duration.ofMillis(200))));
        return true;
    }

    private void startAutoVerification(Player p, Runnable onPass) {
        int seconds = Math.max(1, cfg().getInt("captcha.auto-seconds", 5));
        // zapas na ping: keep-alive z limbo przychodzi co 5 s
        long deadline = System.currentTimeMillis() + (seconds + 15) * 1000L;
        Captcha c = new Captcha(null, onPass, deadline);
        captchas.put(p.getUniqueId(), c);
        c.task = plugin.proxy().getScheduler().buildTask(plugin, () -> autoTick(p, c, seconds))
                .repeat(500, TimeUnit.MILLISECONDS).schedule();
    }

    private void autoTick(Player p, Captcha c, int seconds) {
        if (!p.isActive() || captchas.get(p.getUniqueId()) != c) {
            c.task.cancel();
            return;
        }
        long elapsed = (System.currentTimeMillis() - c.started) / 1000;
        long left = Math.max(0, seconds - elapsed);
        long ping = p.getPing();
        String pingText = ping >= 0 ? String.valueOf(ping) : "…";
        plugin.messages().actionBar(p, "antibot.verify-actionbar", "ping", pingText, "left", left);
        if (elapsed == 0 || elapsed % 2 == 0) {
            p.showTitle(Title.title(plugin.messages().get("antibot.verify-title", "left", left, "ping", pingText),
                    plugin.messages().get("antibot.verify-subtitle", "left", left, "ping", pingText),
                    Title.Times.times(Duration.ZERO, Duration.ofMillis(2500), Duration.ofMillis(300))));
        }
        if (left > 0) return;

        boolean needBrand = cfg().getBoolean("captcha.require-brand", true);
        boolean needPing = cfg().getBoolean("captcha.require-ping", true);
        boolean brandOk = !needBrand || p.getClientBrand() != null;
        boolean pingOk = !needPing || ping >= 0;
        if (brandOk && pingOk) {
            c.task.cancel();
            captchas.remove(p.getUniqueId());
            long hours = cfg().getLong("captcha.remember-hours", 168);
            verified.put(ip(p.getRemoteAddress()), System.currentTimeMillis() + hours * 3_600_000L);
            verifiedDirty = true;
            p.clearTitle();
            plugin.messages().actionBar(p, "antibot.verify-done", "ping", pingText);
            plugin.messages().send(p, "antibot.captcha-ok");
            c.onPass.run();
            return;
        }
        if (System.currentTimeMillis() > c.deadline) {
            c.task.cancel();
            captchas.remove(p.getUniqueId());
            count("weryfikacja");
            block(ip(p.getRemoteAddress()), !brandOk ? Lang.t("brak brand klienta", "no client brand") : Lang.t("brak odpowiedzi na ping", "no ping answer"));
            p.disconnect(plugin.messages().get("antibot.captcha-failed"));
        }
    }

    public boolean hasCaptcha(Player p) {
        return captchas.containsKey(p.getUniqueId());
    }

    public void submitCaptcha(Player p, String input) {
        Captcha c = captchas.get(p.getUniqueId());
        if (c == null) {
            plugin.messages().send(p, "antibot.captcha-none");
            return;
        }
        if (c.code == null) {
            plugin.messages().send(p, "antibot.captcha-none");
            return;
        }
        if (c.code.equals(input.trim())) {
            captchas.remove(p.getUniqueId());
            if (!c.firstJoin) {
                long hours = cfg().getLong("captcha.remember-hours", 168);
                verified.put(ip(p.getRemoteAddress()), System.currentTimeMillis() + hours * 3_600_000L);
                verifiedDirty = true;
            }
            p.clearTitle();
            plugin.messages().send(p, "antibot.captcha-ok");
            c.onPass.run();
            return;
        }
        c.attempts++;
        int max = c.firstJoin ? Math.max(1, plugin.limboConfig().getInt("first-join-captcha.attempts", 3)) : cfg().getInt("captcha.attempts", 3);
        if (c.attempts >= max) {
            captchas.remove(p.getUniqueId());
            count("captcha");
            if (!c.firstJoin) block(ip(p.getRemoteAddress()), Lang.t("zła captcha", "wrong captcha"));
            p.disconnect(plugin.messages().get("antibot.captcha-failed"));
        } else {
            plugin.messages().send(p, "antibot.captcha-wrong", "left", max - c.attempts);
        }
    }

    // ================================================================== administracja

    public void setManualAttack(boolean on) {
        manualAttack = on;
        if (!on) attackUntil = 0;
    }

    public boolean unblock(String ip) {
        blockedReason.remove(ip);
        return blocked.remove(ip) != null;
    }

    public int clearVerified() {
        int n = verified.size();
        verified.clear();
        verifiedDirty = true;
        return n;
    }

    public Map<String, Object> status() {
        long now = System.currentTimeMillis();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", enabled());
        m.put("attack", attack());
        m.put("manualAttack", manualAttack);
        m.put("attackSecondsLeft", attackUntil > now ? (attackUntil - now) / 1000 : 0);
        m.put("cps", lastCps);
        m.put("peakCps", peakCps);
        m.put("totalConnections", totalConnections.get());
        m.put("totalBlocked", totalBlocked.get());
        Map<String, Long> r = new LinkedHashMap<>();
        reasons.forEach((k, v) -> r.put(k, v.get()));
        m.put("reasons", r);
        m.put("verified", verified.size());
        m.put("captchasPending", captchas.size());
        List<Map<String, Object>> b = new ArrayList<>();
        blocked.forEach((ip, until) -> {
            if (until > now) {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("ip", ip);
                x.put("secondsLeft", (until - now) / 1000);
                x.put("reason", blockedReason.getOrDefault(ip, ""));
                b.add(x);
            }
        });
        m.put("blocked", b);
        List<long[]> h;
        synchronized (history) {
            h = new ArrayList<>(history);
        }
        List<Long> cpsHistory = new ArrayList<>();
        for (long[] x : h) cpsHistory.add(x[1]);
        m.put("history", cpsHistory);
        return m;
    }

    private void notifyStaff(String key, Object... kv) {
        Component msg = plugin.messages().get(key, kv);
        for (Player p : plugin.proxy().getAllPlayers()) {
            if (p.hasPermission("proxycore.antibot.notify")) p.sendMessage(msg);
        }
    }

    // ================================================================== zapis

    private void loadVerified() {
        Path f = verifiedFile();
        if (!Files.exists(f)) return;
        try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            Map<String, Long> m = gson.fromJson(r, VERIFIED_TYPE);
            if (m != null) verified.putAll(m);
        } catch (Exception e) {
            plugin.logger().warn(Lang.t("Antybot: nie można wczytać {}", "Antibot: cannot load {}"), f);
        }
    }

    private synchronized void saveVerified() {
        verifiedDirty = false;
        try {
            Files.createDirectories(verifiedFile().getParent());
            try (Writer w = Files.newBufferedWriter(verifiedFile(), StandardCharsets.UTF_8)) {
                gson.toJson(new LinkedHashMap<>(verified), VERIFIED_TYPE, w);
            }
        } catch (IOException e) {
            plugin.logger().warn(Lang.t("Antybot: nie można zapisać zweryfikowanych IP", "Antibot: cannot save verified IPs"));
        }
    }
}
