package dev.sev7ndev.proxycore.auth;

import dev.sev7ndev.proxycore.util.Lang;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.player.GameProfileRequestEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import dev.sev7ndev.proxycore.ProxyCore;
import dev.sev7ndev.proxycore.config.YamlConfig;
import dev.sev7ndev.proxycore.util.Passwords;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

public final class AuthManager {

    public enum LoginType { PREMIUM, SESSION, LOGIN, REGISTER }

    private record IpSession(String ip, long expires) {
    }

    private final ProxyCore plugin;
    private final Set<UUID> authenticated = ConcurrentHashMap.newKeySet();
    private final Set<UUID> joined = ConcurrentHashMap.newKeySet();
    private final Map<UUID, LoginType> loginTypes = new ConcurrentHashMap<>();
    private final Map<UUID, AuthSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, IpSession> ipSessions = new ConcurrentHashMap<>();

    public AuthManager(ProxyCore plugin) {
        this.plugin = plugin;
    }

    private YamlConfig cfg() {
        return plugin.authConfig();
    }

    // ================================================================== stan

    public boolean isAuthenticated(Player p) {
        return authenticated.contains(p.getUniqueId());
    }

    public int authenticatedCount() {
        return authenticated.size();
    }

    public int pendingCount() {
        return sessions.size();
    }

    public LoginType loginType(Player p) {
        return loginTypes.get(p.getUniqueId());
    }

    public Optional<RegisteredServer> limbo() {
        String name = cfg().getString("limbo-server", "limbo");
        return name.isBlank() ? Optional.empty() : plugin.proxy().getServer(name);
    }

    public boolean isLimbo(RegisteredServer server) {
        return server != null && server.getServerInfo().getName().equalsIgnoreCase(cfg().getString("limbo-server", "limbo"));
    }

    private static String ip(Player p) {
        return p.getRemoteAddress().getAddress() == null
                ? p.getRemoteAddress().getHostString()
                : p.getRemoteAddress().getAddress().getHostAddress();
    }

    // ================================================================== eventy

    @Subscribe(priority = -100)
    public EventTask onPreLogin(PreLoginEvent event) {
        return EventTask.async(() -> handlePreLogin(event));
    }

    private void handlePreLogin(PreLoginEvent e) {
        if (!e.getResult().isAllowed()) return;
        String name = e.getUsername();
        String regex = cfg().getString("name-regex", "^[a-zA-Z0-9_]{3,16}$");
        if (!name.matches(regex)) {
            e.setResult(PreLoginEvent.PreLoginComponentResult.denied(plugin.messages().get("auth.invalid-name")));
            return;
        }
        Account acc = plugin.accounts().get(name);
        if (acc != null && !acc.name.equals(name)) {
            e.setResult(PreLoginEvent.PreLoginComponentResult.denied(
                    plugin.messages().get("auth.wrong-case", "name", acc.name, "player", name)));
            return;
        }

        String mode = cfg().getString("premium.mode", "AUTO").toUpperCase(Locale.ROOT);
        boolean online;
        switch (mode) {
            case "OFFLINE_ONLY" -> online = false;
            case "ONLINE_ONLY" -> online = true;
            default -> {
                if (acc != null) {
                    online = acc.premium;
                } else if (!cfg().getBoolean("premium.auto-detect", true)) {
                    online = false;
                } else {
                    PremiumResolver.Result r = plugin.resolver().lookup(name);
                    if (r.status() == PremiumResolver.Status.ERROR) {
                        if ("DENY".equalsIgnoreCase(cfg().getString("premium.on-api-error", "OFFLINE"))) {
                            e.setResult(PreLoginEvent.PreLoginComponentResult.denied(plugin.messages().get("auth.api-error")));
                            return;
                        }
                        online = false;
                    } else {
                        online = r.status() == PremiumResolver.Status.PREMIUM;
                    }
                }
            }
        }
        e.setResult(online
                ? PreLoginEvent.PreLoginComponentResult.forceOnlineMode()
                : PreLoginEvent.PreLoginComponentResult.forceOfflineMode());
    }

    @Subscribe
    public void onGameProfile(GameProfileRequestEvent e) {
        if (e.isOnlineMode() && "OFFLINE".equalsIgnoreCase(cfg().getString("premium.uuid-mode", "ONLINE"))) {
            e.setGameProfile(e.getOriginalProfile().withId(PremiumResolver.offlineUuid(e.getUsername())));
        }
    }

    @Subscribe
    public void onPostLogin(PostLoginEvent e) {
        Player p = e.getPlayer();
        String ip = ip(p);
        long now = System.currentTimeMillis();
        if (p.isOnlineMode()) {
            Account acc = plugin.accounts().get(p.getUsername());
            if (acc == null) {
                acc = new Account(p.getUsername());
                acc.registerIp = ip;
            }
            acc.premium = true;
            acc.premiumUuid = p.getUniqueId().toString();
            acc.lastIp = ip;
            acc.lastLogin = now;
            plugin.accounts().put(acc);
            authenticated.add(p.getUniqueId());
            loginTypes.put(p.getUniqueId(), LoginType.PREMIUM);
            return;
        }
        Account acc = plugin.accounts().get(p.getUsername());
        IpSession s = ipSessions.get(p.getUsername().toLowerCase(Locale.ROOT));
        if (cfg().getBoolean("session.enabled", true) && acc != null && acc.hasPassword()
                && s != null && s.ip.equals(ip) && s.expires > now) {
            acc.lastIp = ip;
            acc.lastLogin = now;
            plugin.accounts().put(acc);
            authenticated.add(p.getUniqueId());
            loginTypes.put(p.getUniqueId(), LoginType.SESSION);
        }
    }

    @Subscribe
    public void onChooseInitial(PlayerChooseInitialServerEvent e) {
        Player p = e.getPlayer();
        Optional<RegisteredServer> limbo = limbo();
        if (isAuthenticated(p)) {
            RegisteredServer direct = plugin.queue().directTarget(p, plugin.queue().defaultCategory());
            if (direct != null) {
                e.setInitialServer(direct);
                return;
            }
            limbo.ifPresent(e::setInitialServer);
            return;
        }
        if (limbo.isPresent()) {
            e.setInitialServer(limbo.get());
        } else {
            plugin.logger().error(Lang.t("Serwer limbo '{}' nie istnieje! Dodaj go w velocity.toml lub w panelu.", "Limbo server '{}' does not exist! Add it in velocity.toml or in the panel."),
                    cfg().getString("limbo-server", "limbo"));
            p.disconnect(plugin.messages().get("auth.no-limbo"));
        }
    }

    @Subscribe
    public void onPostConnect(ServerPostConnectEvent e) {
        Player p = e.getPlayer();
        RegisteredServer current = p.getCurrentServer().map(ServerConnection::getServer).orElse(null);
        if (current == null) return;
        boolean onLimbo = isLimbo(current);
        if (joined.add(p.getUniqueId())) {
            Runnable proceed = () -> {
                if (!p.isActive()) return;
                if (isAuthenticated(p)) {
                    onAuthenticated(p, loginTypes.getOrDefault(p.getUniqueId(), LoginType.LOGIN), onLimbo);
                } else {
                    Account acc = plugin.accounts().get(p.getUsername());
                    AuthSession session = new AuthSession(plugin, p, acc != null && acc.hasPassword());
                    AuthSession old = sessions.put(p.getUniqueId(), session);
                    if (old != null) old.stop();
                    session.start();
                }
            };
            // Captcha przy pierwszym wejściu: nowy gracz non-premium przepisuje kod przed /register
            if (onLimbo && !isAuthenticated(p) && plugin.accounts().get(p.getUsername()) == null
                    && plugin.antiBot().requireJoinCaptcha(p, proceed)) return;
            // Antybot: captcha w limbo przed /register i /login
            if (onLimbo && plugin.antiBot().requireCaptcha(p, proceed)) return;
            proceed.run();
            return;
        }
        if (isAuthenticated(p)) plugin.queue().handlePostConnect(p, onLimbo);
    }

    @Subscribe(priority = Short.MAX_VALUE)
    public void onPreConnect(ServerPreConnectEvent e) {
        Player p = e.getPlayer();
        if (isAuthenticated(p) || p.getCurrentServer().isEmpty()) return;
        if (isLimbo(e.getOriginalServer())) return;
        e.setResult(ServerPreConnectEvent.ServerResult.denied());
        plugin.messages().send(p, "auth.server-blocked");
    }

    @Subscribe(priority = Short.MAX_VALUE)
    public void onCommand(CommandExecuteEvent e) {
        CommandSource src = e.getCommandSource();
        if (!(src instanceof Player p) || isAuthenticated(p)) return;
        String label = e.getCommand().trim().split(" ", 2)[0].toLowerCase(Locale.ROOT);
        int colon = label.indexOf(':');
        if (colon >= 0) label = label.substring(colon + 1);
        if (label.equals("kod") || label.equals("captcha")) return;
        for (String allowed : cfg().getStringList("allowed-commands")) {
            if (allowed.equalsIgnoreCase(label)) return;
        }
        e.setResult(CommandExecuteEvent.CommandResult.denied());
        plugin.messages().send(p, "auth.command-blocked");
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        AuthSession s = sessions.remove(id);
        if (s != null) s.stop();
        authenticated.remove(id);
        joined.remove(id);
        loginTypes.remove(id);
    }

    public void shutdown() {
        for (AuthSession s : sessions.values()) s.stop();
        sessions.clear();
    }

    // ================================================================== akcje graczy

    public Object[] validatePassword(String name, String pw) {
        int min = cfg().getInt("register.min-length", 5);
        int max = cfg().getInt("register.max-length", 32);
        if (pw.length() < min) return new Object[]{"auth.password-too-short", "min", min};
        if (pw.length() > max) return new Object[]{"auth.password-too-long", "max", max};
        if (pw.equalsIgnoreCase(name)) return new Object[]{"auth.password-weak"};
        for (String bad : cfg().getStringList("register.blocked-passwords")) {
            if (bad.equalsIgnoreCase(pw)) return new Object[]{"auth.password-weak"};
        }
        return null;
    }

    private void sendValidation(Player p, Object[] v) {
        Object[] kv = new Object[v.length - 1];
        System.arraycopy(v, 1, kv, 0, kv.length);
        plugin.messages().send(p, (String) v[0], kv);
    }

    public void register(Player p, String pw, String confirm) {
        if (isAuthenticated(p)) {
            plugin.messages().send(p, "auth.already-logged");
            return;
        }
        if (plugin.antiBot().hasCaptcha(p)) {
            plugin.messages().send(p, "antibot.captcha-first");
            return;
        }
        AuthSession s = sessions.get(p.getUniqueId());
        if (s == null || s.busy) return;
        if (s.registered) {
            plugin.messages().send(p, "auth.already-registered");
            return;
        }
        if (!pw.equals(confirm)) {
            plugin.messages().send(p, "auth.password-mismatch");
            return;
        }
        Object[] v = validatePassword(p.getUsername(), pw);
        if (v != null) {
            sendValidation(p, v);
            return;
        }
        String ip = ip(p);
        int maxPerIp = cfg().getInt("register.max-accounts-per-ip", 3);
        if (maxPerIp > 0 && plugin.accounts().countByRegisterIp(ip) >= maxPerIp) {
            plugin.messages().send(p, "auth.too-many-accounts", "max", maxPerIp);
            return;
        }
        s.busy = true;
        plugin.worker().execute(() -> {
            try {
                Account acc = plugin.accounts().get(p.getUsername());
                if (acc == null) acc = new Account(p.getUsername());
                acc.passwordHash = Passwords.hash(pw);
                acc.premium = false;
                acc.registerIp = ip;
                plugin.tracker().onRegistered(p);
                plugin.accounts().put(acc);
                completeAuth(p, LoginType.REGISTER);
            } finally {
                s.busy = false;
            }
        });
    }

    public void login(Player p, String pw) {
        if (isAuthenticated(p)) {
            plugin.messages().send(p, "auth.already-logged");
            return;
        }
        if (plugin.antiBot().hasCaptcha(p)) {
            plugin.messages().send(p, "antibot.captcha-first");
            return;
        }
        AuthSession s = sessions.get(p.getUniqueId());
        if (s == null || s.busy) return;
        Account acc = plugin.accounts().get(p.getUsername());
        if (!s.registered || acc == null || !acc.hasPassword()) {
            plugin.messages().send(p, "auth.not-registered");
            return;
        }
        s.busy = true;
        plugin.worker().execute(() -> {
            try {
                if (Passwords.verify(pw, acc.passwordHash)) {
                    completeAuth(p, LoginType.LOGIN);
                    return;
                }
                s.attempts++;
                int max = cfg().getInt("login.max-attempts", 3);
                int left = max - s.attempts;
                if (left <= 0) {
                    p.disconnect(plugin.messages().get("auth.too-many-attempts"));
                } else {
                    plugin.messages().send(p, "auth.wrong-password", "left", left);
                }
            } finally {
                s.busy = false;
            }
        });
    }

    private void completeAuth(Player p, LoginType type) {
        AuthSession s = sessions.remove(p.getUniqueId());
        if (s != null) s.stop();
        authenticated.add(p.getUniqueId());
        loginTypes.put(p.getUniqueId(), type);
        String ip = ip(p);
        Account acc = plugin.accounts().get(p.getUsername());
        if (acc != null) {
            acc.lastIp = ip;
            acc.lastLogin = System.currentTimeMillis();
            plugin.accounts().put(acc);
        }
        if (cfg().getBoolean("session.enabled", true)) {
            long ttl = cfg().getLong("session.minutes", 30) * 60_000L;
            ipSessions.put(p.getUsername().toLowerCase(Locale.ROOT), new IpSession(ip, System.currentTimeMillis() + ttl));
        }
        boolean onLimbo = p.getCurrentServer().map(c -> isLimbo(c.getServer())).orElse(false);

        // Krótka „weryfikacja antybota” po poprawnym haśle, potem ptaszek ✔ i dalej do kolejki.
        long delay = cfg().getLong("login.confirm-delay-ms", 1000);
        if (delay > 0) {
            long ping = p.getPing();
            plugin.messages().title(p, "titles.verifying", 0, delay + 400, 0, "player", p.getUsername());
            plugin.messages().actionBar(p, "antibot.verify-actionbar", "ping", ping >= 0 ? ping : "…", "left", 1);
            plugin.proxy().getScheduler().buildTask(plugin, () -> {
                if (p.isActive()) onAuthenticated(p, type, onLimbo);
            }).delay(delay, TimeUnit.MILLISECONDS).schedule();
        } else {
            onAuthenticated(p, type, onLimbo);
        }
    }

    private void onAuthenticated(Player p, LoginType type, boolean onLimbo) {
        String key = switch (type) {
            case PREMIUM -> "premium";
            case SESSION -> "session";
            case REGISTER -> "register";
            case LOGIN -> "login";
        };
        plugin.messages().send(p, "auth." + key + "-success", "player", p.getUsername());
        plugin.messages().title(p, "titles.success-" + key, 100, 2500, 600, "player", p.getUsername());
        long ping = p.getPing();
        plugin.messages().actionBar(p, "antibot.verify-done", "ping", ping >= 0 ? ping : "…");
        plugin.welcomeTexts().send(p);
        if (onLimbo) plugin.queue().join(p, plugin.queue().defaultCategory(), false);
    }

    public void changePassword(Player p, String oldPw, String newPw) {
        Account acc = plugin.accounts().get(p.getUsername());
        if (!isAuthenticated(p) || p.isOnlineMode() || acc == null || !acc.hasPassword()) {
            plugin.messages().send(p, "auth.only-cracked");
            return;
        }
        Object[] v = validatePassword(p.getUsername(), newPw);
        if (v != null) {
            sendValidation(p, v);
            return;
        }
        plugin.worker().execute(() -> {
            if (!Passwords.verify(oldPw, acc.passwordHash)) {
                plugin.messages().send(p, "auth.wrong-old-password");
                return;
            }
            acc.passwordHash = Passwords.hash(newPw);
            plugin.accounts().put(acc);
            plugin.messages().send(p, "auth.password-changed");
        });
    }

    public void enablePremium(Player p) {
        if (!isAuthenticated(p)) return;
        if (p.isOnlineMode()) {
            plugin.messages().send(p, "auth.premium-already");
            return;
        }
        plugin.messages().send(p, "auth.premium-checking");
        plugin.worker().execute(() -> {
            PremiumResolver.Result r = plugin.resolver().lookup(p.getUsername());
            switch (r.status()) {
                case PREMIUM -> {
                    Account acc = plugin.accounts().get(p.getUsername());
                    if (acc == null) acc = new Account(p.getUsername());
                    acc.premium = true;
                    plugin.accounts().put(acc);
                    ipSessions.remove(p.getUsername().toLowerCase(Locale.ROOT));
                    p.disconnect(plugin.messages().get("auth.premium-enabled"));
                }
                case CRACKED -> plugin.messages().send(p, "auth.premium-not-premium");
                case ERROR -> plugin.messages().send(p, "auth.premium-api-error");
            }
        });
    }

    public void disablePremium(Player p, String pw, String confirm) {
        if (!isAuthenticated(p) || !p.isOnlineMode()) {
            plugin.messages().send(p, "auth.cracked-only-premium");
            return;
        }
        if (!pw.equals(confirm)) {
            plugin.messages().send(p, "auth.password-mismatch");
            return;
        }
        Object[] v = validatePassword(p.getUsername(), pw);
        if (v != null) {
            sendValidation(p, v);
            return;
        }
        plugin.worker().execute(() -> {
            Account acc = plugin.accounts().get(p.getUsername());
            if (acc == null) acc = new Account(p.getUsername());
            acc.premium = false;
            acc.passwordHash = Passwords.hash(pw);
            plugin.accounts().put(acc);
            p.disconnect(plugin.messages().get("auth.cracked-enabled"));
        });
    }

    // ================================================================== akcje administracyjne

    public boolean adminUnregister(String name) {
        Account acc = plugin.accounts().remove(name);
        ipSessions.remove(name.toLowerCase(Locale.ROOT));
        plugin.proxy().getPlayer(name).ifPresent(p -> p.disconnect(plugin.messages().get("auth.account-changed-kick")));
        return acc != null;
    }

    public boolean adminSetPremium(String name, boolean premium) {
        Account acc = plugin.accounts().get(name);
        if (acc == null) {
            acc = new Account(name);
        }
        acc.premium = premium;
        plugin.accounts().put(acc);
        ipSessions.remove(name.toLowerCase(Locale.ROOT));
        plugin.proxy().getPlayer(name).ifPresent(p -> p.disconnect(plugin.messages().get("auth.account-changed-kick")));
        return true;
    }

    public void adminSetPassword(String name, String password) {
        Account acc = plugin.accounts().get(name);
        if (acc == null) acc = new Account(name);
        acc.passwordHash = Passwords.hash(password);
        acc.premium = false;
        plugin.accounts().put(acc);
        ipSessions.remove(name.toLowerCase(Locale.ROOT));
    }
}
