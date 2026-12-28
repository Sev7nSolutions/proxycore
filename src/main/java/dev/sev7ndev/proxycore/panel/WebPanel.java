package dev.sev7ndev.proxycore.panel;

import dev.sev7ndev.proxycore.util.Lang;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import dev.sev7ndev.proxycore.ProxyCore;
import dev.sev7ndev.proxycore.auth.Account;
import dev.sev7ndev.proxycore.auth.PremiumResolver;
import dev.sev7ndev.proxycore.config.YamlConfig;
import dev.sev7ndev.proxycore.queue.QueueCategory;
import dev.sev7ndev.proxycore.punish.Punishment;
import dev.sev7ndev.proxycore.queue.QueueManager;
import dev.sev7ndev.proxycore.util.Durations;
import dev.sev7ndev.proxycore.util.Passwords;
import dev.sev7ndev.proxycore.util.Text;
import dev.sev7ndev.proxycore.util.Versions;
import net.kyori.adventure.text.Component;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class WebPanel {

    private static final String COOKIE = "pc_session";
    private static final int MAX_BODY = 2 * 1024 * 1024;
    private static final int MAX_FAILS = 5;
    private static final long LOCK_MS = 5 * 60_000L;

    private record Fail(int count, long until) {
    }

    private static final class ApiError extends RuntimeException {
        final int code;

        ApiError(int code, String msg) {
            super(msg);
            this.code = code;
        }
    }

    private final ProxyCore plugin;
    private final Gson gson = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    private final Map<String, Long> tokens = new ConcurrentHashMap<>();
    private final Map<String, Fail> fails = new ConcurrentHashMap<>();
    private HttpServer server;
    private ExecutorService executor;
    private String base = "/proxy";
    private boolean https;
    private String indexHtml = "";

    public WebPanel(ProxyCore plugin) {
        this.plugin = plugin;
    }

    // ================================================================== start / stop

    public void start() {
        YamlConfig c = plugin.config();
        if (!c.getBoolean("panel.enabled", true)) return;
        try (InputStream in = dev.sev7ndev.proxycore.util.Lang.class.getResourceAsStream(
                dev.sev7ndev.proxycore.util.Lang.res("panel/index.html"))) {
            indexHtml = in == null ? "Brak pliku panelu" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            plugin.logger().error(Lang.t("Nie można wczytać panelu", "Cannot load the panel"), e);
            return;
        }
        base = normalizeBase(c.getString("panel.path", "/proxy"));
        String host = c.getString("panel.host", "0.0.0.0");
        int port = c.getInt("panel.port", 8443);
        String generated = ensurePassword();
        try {
            InetSocketAddress addr = new InetSocketAddress(host, port);
            https = false;
            if (c.getBoolean("panel.https.enabled", true)) {
                SSLContext ctx = createSsl();
                if (ctx != null) {
                    HttpsServer hs = HttpsServer.create(addr, 0);
                    hs.setHttpsConfigurator(new HttpsConfigurator(ctx));
                    server = hs;
                    https = true;
                } else {
                    plugin.logger().warn(Lang.t("HTTPS niedostępne — panel działa po HTTP.", "HTTPS unavailable — the panel runs over HTTP."));
                }
            }
            if (server == null) server = HttpServer.create(addr, 0);
            server.createContext("/", this::handle);
            AtomicInteger n = new AtomicInteger();
            executor = Executors.newFixedThreadPool(4, r -> {
                Thread t = new Thread(r, "MineVelocity-Panel-" + n.incrementAndGet());
                t.setDaemon(true);
                return t;
            });
            server.setExecutor(executor);
            server.start();
        } catch (IOException e) {
            plugin.logger().error(Lang.t("Nie udało się uruchomić panelu WWW na porcie {}: {}", "Could not start the web panel on port {}: {}"), port, e.getMessage());
            server = null;
            return;
        }
        printBanner(generated);
    }

    public void stop() {
        if (server != null) server.stop(0);
        if (executor != null) executor.shutdownNow();
    }

    private static String normalizeBase(String p) {
        String s = p == null ? "" : p.trim();
        if (!s.startsWith("/")) s = "/" + s;
        while (s.length() > 1 && s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s.equals("/") ? "/proxy" : s;
    }

    private String ensurePassword() {
        boolean everyStart = plugin.config().getBoolean("panel.new-password-every-start", true);
        if (!everyStart && !plugin.config().getString("panel.password-hash", "").isBlank()) return null;
        String pw = Passwords.randomPassword(20);
        plugin.config().set("panel.password-hash", Passwords.hash(pw));
        try {
            plugin.config().save();
        } catch (IOException e) {
            plugin.logger().error(Lang.t("Nie można zapisać hasła panelu", "Cannot save the panel password"), e);
        }
        return pw;
    }

    public void resetPassword() {
        String pw = Passwords.randomPassword(20);
        plugin.config().set("panel.password-hash", Passwords.hash(pw));
        try {
            plugin.config().save();
        } catch (IOException e) {
            plugin.logger().error(Lang.t("Nie można zapisać hasła panelu", "Cannot save the panel password"), e);
        }
        tokens.clear();
        printBanner(pw);
    }

    public String publicUrl() {
        String custom = plugin.config().getString("panel.public-url", "");
        if (!custom.isBlank()) return custom;
        int port = plugin.config().getInt("panel.port", 8443);
        String scheme = https ? "https" : "http";
        boolean defaultPort = (https && port == 443) || (!https && port == 80);
        return scheme + "://" + guessIp() + (defaultPort ? "" : ":" + port) + base;
    }

    private static String guessIp() {
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) {
        }
        return "IP_SERWERA";
    }

    private void printBanner(String password) {
        var log = plugin.logger();
        log.info("");
        log.info("  ┌──────────────────────────────────────────────────────┐");
        log.info(Lang.t("  │  MineVelocity • Panel WWW                            │", "  │  MineVelocity • Web panel                            │"));
        log.info(Lang.t("  │  Adres: {}", "  │  Address: {}"), publicUrl());
        if (password != null) {
            log.warn(Lang.t("  │  HASŁO: {}", "  │  PASSWORD: {}"), password);
            if (plugin.config().getBoolean("panel.new-password-every-start", true)) {
                log.info(Lang.t("  │  Hasło zmienia się przy każdym restarcie proxy.", "  │  The password changes on every proxy restart."));
            } else {
                log.warn(Lang.t("  │  Zapisz je — nie zostanie pokazane ponownie.", "  │  Save it — it won't be shown again."));
            }
            log.info(Lang.t("  │  Nowe hasło od razu: w konsoli wpisz  minevelocity resetpassword", "  │  New password right away: type  minevelocity resetpassword  in the console"));
        }
        if (https) log.info(Lang.t("  │  Certyfikat samopodpisany — przeglądarka pokaże ostrzeżenie.", "  │  Self-signed certificate — the browser will show a warning."));
        log.info("  └──────────────────────────────────────────────────────┘");
        log.info("");
    }

    // ================================================================== SSL

    private SSLContext createSsl() {
        YamlConfig c = plugin.config();
        Path ks = plugin.dataDir().resolve(c.getString("panel.https.keystore", "panel-keystore.p12"));
        String pass = c.getString("panel.https.keystore-password", "");
        try {
            if (!Files.exists(ks)) {
                if (!c.getBoolean("panel.https.auto-generate", true)) {
                    plugin.logger().warn(Lang.t("Brak pliku {} — wyłącz https lub dodaj certyfikat.", "File {} missing — turn off https or add a certificate."), ks);
                    return null;
                }
                if (pass.isBlank()) {
                    pass = Passwords.randomPassword(24);
                    c.set("panel.https.keystore-password", pass);
                    c.save();
                }
                if (!generateKeystore(ks, pass)) return null;
            }
            KeyStore store = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(ks)) {
                store.load(in, pass.toCharArray());
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(store, pass.toCharArray());
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(kmf.getKeyManagers(), null, new SecureRandom());
            return ctx;
        } catch (Exception e) {
            plugin.logger().warn(Lang.t("Nie można przygotować HTTPS: {}", "Cannot set up HTTPS: {}"), e.getMessage());
            return null;
        }
    }

    private boolean generateKeystore(Path ks, String pass) {
        boolean win = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        Path keytool = Path.of(System.getProperty("java.home"), "bin", win ? "keytool.exe" : "keytool");
        if (!Files.exists(keytool)) {
            plugin.logger().warn(Lang.t("Nie znaleziono keytool ({}), nie mogę wygenerować certyfikatu.", "keytool not found ({}), cannot generate a certificate."), keytool);
            return false;
        }
        try {
            String ip = guessIp();
            String san = "dns:localhost,ip:127.0.0.1" + (ip.matches("\\d+\\.\\d+\\.\\d+\\.\\d+") ? ",ip:" + ip : "");
            ProcessBuilder pb = new ProcessBuilder(keytool.toString(),
                    "-genkeypair", "-alias", "proxycore", "-keyalg", "RSA", "-keysize", "2048",
                    "-validity", "3650", "-storetype", "PKCS12",
                    "-keystore", ks.toAbsolutePath().toString(),
                    "-storepass:env", "PC_KS_PASS", "-keypass:env", "PC_KS_PASS",
                    "-dname", "CN=MineVelocity, O=sev7ndev",
                    "-ext", "SAN=" + san);
            pb.environment().put("PC_KS_PASS", pass);
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            byte[] out = proc.getInputStream().readAllBytes();
            if (!proc.waitFor(30, TimeUnit.SECONDS) || proc.exitValue() != 0) {
                plugin.logger().warn(Lang.t("keytool nie zadziałał: {}", "keytool failed: {}"), new String(out, StandardCharsets.UTF_8).trim());
                return false;
            }
            plugin.logger().info(Lang.t("Wygenerowano samopodpisany certyfikat panelu: {}", "Generated a self-signed panel certificate: {}"), ks.getFileName());
            return true;
        } catch (Exception e) {
            plugin.logger().warn(Lang.t("Nie udało się wygenerować certyfikatu: {}", "Could not generate a certificate: {}"), e.getMessage());
            return false;
        }
    }

    // ================================================================== HTTP

    private void handle(HttpExchange ex) {
        try {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
            var h = ex.getResponseHeaders();
            h.set("X-Frame-Options", "DENY");
            h.set("X-Content-Type-Options", "nosniff");
            h.set("Referrer-Policy", "no-referrer");
            h.set("Cache-Control", "no-store");

            if (path.equals("/") || path.isEmpty()) {
                redirect(ex, base + "/");
                return;
            }
            if (!path.equals(base) && !path.startsWith(base + "/")) {
                sendText(ex, 404, "text/plain", "404");
                return;
            }
            String rel = path.substring(base.length());
            if (rel.isEmpty()) {
                redirect(ex, base + "/");
                return;
            }
            if (rel.equals("/") || rel.equals("/index.html")) {
                h.set("Content-Security-Policy", "default-src 'self'; script-src 'self' 'unsafe-inline'; "
                        + "style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; font-src https://fonts.gstatic.com; "
                        + "img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'");
                sendText(ex, 200, "text/html; charset=utf-8", indexHtml.replace("__BASE__", base));
                return;
            }
            if (!rel.startsWith("/api/")) {
                sendText(ex, 404, "text/plain", "404");
                return;
            }
            String api = rel.substring(4);
            if (api.equals("/login") && method.equals("POST")) {
                login(ex);
                return;
            }
            if (!authorized(ex)) throw new ApiError(401, Lang.t("Zaloguj się", "Please sign in"));
            if (!method.equals("GET") && !"1".equals(ex.getRequestHeaders().getFirst("X-ProxyCore"))) {
                throw new ApiError(403, Lang.t("Brak nagłówka X-ProxyCore", "Missing X-ProxyCore header"));
            }
            Object result = route(api, method, ex);
            json(ex, 200, result == null ? Map.of("ok", true) : result);
        } catch (ApiError e) {
            safeJson(ex, e.code, Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            safeJson(ex, 400, Map.of("error", String.valueOf(e.getMessage())));
        } catch (Exception e) {
            plugin.logger().warn(Lang.t("Błąd panelu WWW", "Web panel error"), e);
            safeJson(ex, 500, Map.of("error", Lang.t("Błąd serwera: ", "Server error: ") + e.getClass().getSimpleName()));
        } finally {
            ex.close();
        }
    }

    private Object route(String api, String method, HttpExchange ex) throws IOException {
        String[] seg = api.substring(1).split("/");
        String r = seg[0];
        switch (method + " " + r) {
            case "POST logout" -> {
                String t = cookie(ex);
                if (t != null) tokens.remove(t);
                ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=; Path=" + base + "; Max-Age=0; HttpOnly; SameSite=Strict");
                return null;
            }
            case "GET me" -> {
                return Map.of("ok", true, "author", "sev7ndev");
            }
            case "GET overview" -> {
                return overview();
            }
            case "GET config" -> {
                return getConfig(seg.length > 1 ? seg[1] : "");
            }
            case "PUT config" -> {
                putConfig(seg.length > 1 ? seg[1] : "", body(ex));
                String err = plugin.reload();
                if (err != null) throw new ApiError(500, Lang.t("Zapisano, ale przeładowanie się nie udało: ", "Saved, but the reload failed: ") + err);
                return null;
            }
            case "POST preview" -> {
                Map<String, Object> b = body(ex);
                String text = str(b.get("text"));
                if (text.contains("{head:") || text.contains("{pad}")) {
                    String[] head = dev.sev7ndev.proxycore.texts.SkinFace.steveRows();
                    for (int i = 0; i < 8; i++) text = text.replace("{head:" + i + "}", head[i]);
                    text = text.replace("{pad}", "  ");
                }
                Component c = Text.mm(text, "online", plugin.proxy().getPlayerCount(), "max", 1337,
                        "player", "Steve", "version", Versions.name(ProtocolVersion.MAXIMUM_VERSION),
                        "min", plugin.versionGuard().minName(), "maxver", plugin.versionGuard().maxName(),
                        "date", "06.12.2026 12:00", "prefix", plugin.messages().prefix(),
                        "time", 42, "position", 1, "size", 7, "category", "LOBBY", "id", "lobby");
                return Map.of("html", Text.toHtml(c));
            }
            case "POST preview-text" -> {
                // cały plik tekstu po wejściu: komentarze, {pad} i głowa (Steve) jak w grze
                String text = str(body(ex).get("text"));
                List<String> lines = dev.sev7ndev.proxycore.texts.WelcomeTexts.render(
                        java.util.Arrays.asList(text.replace("\r", "").split("\n", -1)), null,
                        "player", "Steve", "online", plugin.proxy().getPlayerCount(),
                        "date", "06.12.2026 12:00", "prefix", plugin.messages().prefix());
                StringBuilder html = new StringBuilder();
                for (String line : lines) {
                    if (!html.isEmpty()) html.append("<br>");
                    html.append(line.isEmpty() ? "&nbsp;" : Text.toHtml(Text.mm(line)));
                }
                return Map.of("html", html.toString());
            }
            case "GET versions" -> {
                List<Map<String, Object>> out = new ArrayList<>();
                List<ProtocolVersion> known = Versions.known();
                Collections.reverse(known);
                for (ProtocolVersion v : known) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("protocol", v.getProtocol());
                    m.put("name", Versions.name(v));
                    m.put("low", Versions.lowName(v));
                    m.put("all", v.getVersionsSupportedBy());
                    out.add(m);
                }
                return out;
            }
            case "GET providers" -> {
                List<Map<String, Object>> out = new ArrayList<>();
                for (PremiumResolver.Provider p : PremiumResolver.Provider.values()) {
                    out.add(Map.of("id", p.name(), "description", p.description));
                }
                return out;
            }
            case "GET servers" -> {
                return servers();
            }
            case "POST servers" -> {
                Map<String, Object> b = body(ex);
                plugin.servers().add(str(b.get("name")).trim(), str(b.get("address")).trim());
                return null;
            }
            case "DELETE servers" -> {
                if (seg.length < 2) throw new ApiError(400, Lang.t("Brak nazwy", "Missing name"));
                plugin.servers().remove(decode(seg[1]));
                return null;
            }
            case "GET players" -> {
                return players();
            }
            case "POST players" -> {
                Map<String, Object> b = body(ex);
                String action = seg.length > 1 ? seg[1] : "";
                Player p = plugin.proxy().getPlayer(str(b.get("name"))).orElseThrow(() -> new ApiError(404, Lang.t("Gracz jest offline", "The player is offline")));
                switch (action) {
                    case "kick" -> {
                        String reason = str(b.get("reason"));
                        p.disconnect(Text.mm(reason.isBlank() ? Lang.t("<red>Zostałeś wyrzucony z serwera.", "<red>You were kicked from the server.") : reason));
                    }
                    case "send" -> {
                        if (!plugin.auth().isAuthenticated(p)) throw new ApiError(400, Lang.t("Gracz nie jest zalogowany", "The player is not logged in"));
                        plugin.queue().join(p, str(b.get("category")), true);
                    }
                    case "message" -> p.sendMessage(Text.mm(str(b.get("message"))));
                    default -> throw new ApiError(404, Lang.t("Nieznana akcja", "Unknown action"));
                }
                return null;
            }
            case "GET accounts" -> {
                return accounts(query(ex).getOrDefault("q", ""));
            }
            case "POST accounts" -> {
                Map<String, Object> b = body(ex);
                String name = str(b.get("name")).trim();
                if (name.isEmpty()) throw new ApiError(400, Lang.t("Brak nicku", "Missing nickname"));
                String action = seg.length > 1 ? seg[1] : "";
                switch (action) {
                    case "delete" -> {
                        if (!plugin.auth().adminUnregister(name)) throw new ApiError(404, Lang.t("Brak konta", "No such account"));
                    }
                    case "premium" -> plugin.auth().adminSetPremium(name, Boolean.TRUE.equals(b.get("premium")));
                    case "password" -> {
                        String pw = str(b.get("password"));
                        if (pw.length() < 4) throw new ApiError(400, Lang.t("Hasło jest za krótkie", "The password is too short"));
                        plugin.auth().adminSetPassword(name, pw);
                    }
                    default -> throw new ApiError(404, Lang.t("Nieznana akcja", "Unknown action"));
                }
                return null;
            }
            case "GET texts" -> {
                List<Map<String, Object>> out = new ArrayList<>();
                for (String f : plugin.welcomeTexts().list()) {
                    out.add(Map.of("file", f, "content", plugin.welcomeTexts().read(f)));
                }
                return out;
            }
            case "PUT texts" -> {
                Map<String, Object> b = body(ex);
                plugin.welcomeTexts().write(str(b.get("file")).trim(), str(b.get("content")));
                return null;
            }
            case "DELETE texts" -> {
                if (seg.length < 2) throw new ApiError(400, Lang.t("Brak nazwy pliku", "Missing file name"));
                plugin.welcomeTexts().delete(decode(seg[1]));
                return null;
            }
            case "GET queues" -> {
                return queues();
            }
            case "POST broadcast" -> {
                String msg = str(body(ex).get("message"));
                if (msg.isBlank()) throw new ApiError(400, Lang.t("Pusta wiadomość", "Empty message"));
                plugin.proxy().sendMessage(Text.mm(msg, "prefix", plugin.messages().prefix()));
                return null;
            }
            case "POST reload" -> {
                String err = plugin.reload();
                if (err != null) throw new ApiError(500, err);
                return null;
            }
            case "POST password" -> {
                Map<String, Object> b = body(ex);
                if (!Passwords.verify(str(b.get("current")), plugin.config().getString("panel.password-hash", ""))) {
                    throw new ApiError(400, Lang.t("Obecne hasło jest nieprawidłowe", "The current password is wrong"));
                }
                String next = str(b.get("next"));
                if (next.length() < 8) throw new ApiError(400, Lang.t("Nowe hasło musi mieć min. 8 znaków", "The new password must be at least 8 characters"));
                plugin.config().set("panel.password-hash", Passwords.hash(next));
                plugin.config().save();
                String keep = cookie(ex);
                tokens.keySet().removeIf(t -> !t.equals(keep));
                return null;
            }
            // ---------------------------------------------------------- profil gracza
            case "GET profile" -> {
                String name = query(ex).getOrDefault("name", "").trim();
                if (name.isEmpty()) throw new ApiError(400, Lang.t("Podaj nick", "Enter a nickname"));
                return profile(name);
            }
            // ---------------------------------------------------------- planowana przerwa
            case "GET maintenance" -> {
                return plugin.maintenance().status();
            }
            case "POST maintenance" -> {
                Map<String, Object> b = body(ex);
                String action = seg.length > 1 ? seg[1] : "";
                switch (action) {
                    case "schedule" -> {
                        long start = b.get("start") instanceof Number n ? n.longValue() : 0;
                        long end = b.get("end") instanceof Number n ? n.longValue() : 0;
                        if (start <= 0) throw new ApiError(400, Lang.t("Podaj datę i godzinę początku", "Enter the start date and time"));
                        plugin.maintenance().schedule(start, end, str(b.get("reason")).trim());
                    }
                    case "cancel" -> plugin.maintenance().cancel();
                    case "now" -> {
                        boolean on = Boolean.TRUE.equals(b.get("on"));
                        plugin.config().set("maintenance.enabled", on);
                        if (!on) plugin.config().set("maintenance.schedule.end", 0L);
                        plugin.config().save();
                        String err = plugin.reload();
                        if (err != null) throw new ApiError(500, err);
                    }
                    default -> throw new ApiError(404, Lang.t("Nieznana akcja", "Unknown action"));
                }
                return plugin.maintenance().status();
            }
            // ---------------------------------------------------------- antybot
            case "GET antibot" -> {
                return plugin.antiBot().status();
            }
            case "POST antibot" -> {
                Map<String, Object> b = body(ex);
                String action = seg.length > 1 ? seg[1] : "";
                switch (action) {
                    case "unblock" -> {
                        if (!plugin.antiBot().unblock(str(b.get("ip")))) throw new ApiError(404, Lang.t("Ten adres nie jest zablokowany", "This address is not blocked"));
                    }
                    case "clear-verified" -> {
                        return Map.of("cleared", plugin.antiBot().clearVerified());
                    }
                    case "attack" -> plugin.antiBot().setManualAttack(Boolean.TRUE.equals(b.get("on")));
                    default -> throw new ApiError(404, Lang.t("Nieznana akcja", "Unknown action"));
                }
                return null;
            }
            // ---------------------------------------------------------- limbo
            case "GET limbo" -> {
                return plugin.limbo().status();
            }
            // ---------------------------------------------------------- kary
            case "GET punishments" -> {
                Map<String, String> q = query(ex);
                List<Map<String, Object>> out = new ArrayList<>();
                for (Punishment p : plugin.punish().search(q.getOrDefault("q", ""),
                        "1".equals(q.get("active")), q.getOrDefault("type", ""), 300)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", p.id);
                    m.put("type", p.type.name());
                    m.put("target", p.target);
                    m.put("ip", p.ip);
                    m.put("reason", p.reason);
                    m.put("operator", p.operator);
                    m.put("created", p.created);
                    m.put("expires", p.expires);
                    m.put("active", p.isActive());
                    m.put("revoked", p.revoked);
                    m.put("revokedBy", p.revokedBy);
                    out.add(m);
                }
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("items", out);
                res.put("activeBans", plugin.punish().activeCount(Punishment.Type.BAN));
                res.put("activeMutes", plugin.punish().activeCount(Punishment.Type.MUTE));
                return res;
            }
            case "POST punishments" -> {
                Map<String, Object> b = body(ex);
                String action = seg.length > 1 ? seg[1] : "";
                if (action.equals("revoke")) {
                    Object idObj = b.get("id");
                    int id = idObj instanceof Number n ? n.intValue() : -1;
                    if (!plugin.punish().revoke(id, "Panel")) throw new ApiError(404, Lang.t("Kara nie jest aktywna", "The punishment is not active"));
                    return null;
                }
                String type = str(b.get("type")).toUpperCase(Locale.ROOT);
                String target = str(b.get("target")).trim();
                String reason = str(b.get("reason")).trim();
                if (target.isEmpty()) throw new ApiError(400, Lang.t("Podaj nick gracza", "Enter a player nickname"));
                String durRaw = str(b.get("duration")).trim();
                long duration = durRaw.isEmpty() ? 0 : Durations.parse(durRaw);
                if (duration < 0) throw new ApiError(400, Lang.t("Nieprawidłowy czas (np. 30m, 2h, 7d, 1d12h)", "Invalid time (e.g. 30m, 2h, 7d, 1d12h)"));
                Punishment p;
                switch (type) {
                    case "BAN" -> p = plugin.punish().ban(target, duration, reason, "Panel");
                    case "IPBAN" -> {
                        String ip = plugin.punish().resolveIp(target);
                        if (ip == null) throw new ApiError(400, Lang.t("Nie znam IP gracza ", "Unknown IP for player ") + target);
                        p = plugin.punish().banIp(ip, ip.equals(target) ? null : target, duration, reason, "Panel");
                    }
                    case "MUTE" -> p = plugin.punish().mute(target, duration, reason, "Panel");
                    case "KICK" -> {
                        Player pl = plugin.proxy().getPlayer(target).orElseThrow(() -> new ApiError(404, Lang.t("Gracz jest offline", "The player is offline")));
                        p = plugin.punish().kick(pl, reason, "Panel");
                    }
                    default -> throw new ApiError(400, Lang.t("Nieznany typ kary", "Unknown punishment type"));
                }
                return Map.of("id", p.id);
            }
            default -> throw new ApiError(404, Lang.t("Nieznany endpoint", "Unknown endpoint"));
        }
    }

    // ================================================================== logowanie do panelu

    private void login(HttpExchange ex) throws IOException {
        String ip = ex.getRemoteAddress().getAddress().getHostAddress();
        long now = System.currentTimeMillis();
        Fail f = fails.get(ip);
        if (f != null && f.until > now) {
            throw new ApiError(429, Lang.t("Zbyt wiele prób — spróbuj za ", "Too many attempts — try again in ") + ((f.until - now) / 1000 + 1) + "s");
        }
        Map<String, Object> b = body(ex);
        String pw = str(b.get("password"));
        if (!Passwords.verify(pw, plugin.config().getString("panel.password-hash", ""))) {
            int count = f == null ? 1 : f.count + 1;
            fails.put(ip, new Fail(count >= MAX_FAILS ? 0 : count, count >= MAX_FAILS ? now + LOCK_MS : 0));
            plugin.logger().warn(Lang.t("Nieudane logowanie do panelu WWW z {}", "Failed web panel login from {}"), ip);
            throw new ApiError(401, Lang.t("Nieprawidłowe hasło", "Wrong password"));
        }
        fails.remove(ip);
        long hours = Math.max(1, plugin.config().getLong("panel.session-hours", 12));
        String token = Passwords.randomToken(32);
        tokens.put(token, now + hours * 3_600_000L);
        tokens.values().removeIf(exp -> exp < now);
        ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=" + token + "; Path=" + base + "; Max-Age=" + hours * 3600
                + "; HttpOnly; SameSite=Strict" + (https ? "; Secure" : ""));
        plugin.logger().info(Lang.t("Zalogowano do panelu WWW z {}", "Web panel login from {}"), ip);
        json(ex, 200, Map.of("ok", true));
    }

    private boolean authorized(HttpExchange ex) {
        String t = cookie(ex);
        if (t == null) return false;
        Long exp = tokens.get(t);
        if (exp == null) return false;
        if (exp < System.currentTimeMillis()) {
            tokens.remove(t);
            return false;
        }
        return true;
    }

    private static String cookie(HttpExchange ex) {
        List<String> headers = ex.getRequestHeaders().get("Cookie");
        if (headers == null) return null;
        for (String header : headers) {
            for (String part : header.split(";")) {
                String p = part.trim();
                if (p.startsWith(COOKIE + "=")) return p.substring(COOKIE.length() + 1);
            }
        }
        return null;
    }

    // ================================================================== dane

    private Map<String, YamlConfig> configs() {
        Map<String, YamlConfig> m = new LinkedHashMap<>();
        m.put("config", plugin.config());
        m.put("auth", plugin.authConfig());
        m.put("motd", plugin.motdConfig());
        m.put("protocol", plugin.protocolConfig());
        m.put("queue", plugin.queueConfig());
        m.put("whitelist", plugin.whitelistConfig());
        m.put("messages", plugin.messagesConfig());
        m.put("limbo", plugin.limboConfig());
        m.put("antibot", plugin.antibotConfig());
        m.put("punish", plugin.punishConfig());
        return m;
    }

    @SuppressWarnings("unchecked")
    private Object getConfig(String name) {
        YamlConfig c = configs().get(name);
        if (c == null) throw new ApiError(404, Lang.t("Nieznany plik", "Unknown file"));
        Map<String, Object> snap = c.snapshot();
        if (name.equals("config") && snap.get("panel") instanceof Map<?, ?> panel) {
            Map<String, Object> p = (Map<String, Object>) panel;
            p.remove("password-hash");
            if (p.get("https") instanceof Map<?, ?> h) ((Map<String, Object>) h).remove("keystore-password");
        }
        return snap;
    }

    private void putConfig(String name, Map<String, Object> data) throws IOException {
        YamlConfig c = configs().get(name);
        if (c == null) throw new ApiError(404, Lang.t("Nieznany plik", "Unknown file"));
        if (name.equals("config")) {
            String hash = plugin.config().getString("panel.password-hash", "");
            String ksPass = plugin.config().getString("panel.https.keystore-password", "");
            // stan i plan przerwy zmienia tylko planowanie (żeby stara karta panelu go nie nadpisała)
            boolean mEnabled = plugin.config().getBoolean("maintenance.enabled", false);
            long mStart = plugin.config().getLong("maintenance.schedule.start", 0);
            long mEnd = plugin.config().getLong("maintenance.schedule.end", 0);
            String mReason = plugin.config().getString("maintenance.schedule.reason", "");
            c.replace(data);
            c.set("panel.password-hash", hash);
            c.set("panel.https.keystore-password", ksPass);
            c.set("maintenance.enabled", mEnabled);
            c.set("maintenance.schedule.start", mStart);
            c.set("maintenance.schedule.end", mEnd);
            c.set("maintenance.schedule.reason", mReason);
        } else if (name.equals("queue")) {
            Object cats = data.get("categories");
            if (cats instanceof Map<?, ?> m) {
                for (Object k : m.keySet()) {
                    if (!String.valueOf(k).matches("^[a-z0-9_-]{1,32}$")) {
                        throw new ApiError(400, Lang.t("Nieprawidłowe ID trybu: ", "Invalid game mode ID: ") + k + Lang.t(" (małe litery, cyfry, - _)", " (lowercase letters, digits, - _)"));
                    }
                }
            }
            c.replace(data);
        } else {
            c.replace(data);
        }
        c.save();
    }

    private Map<String, Object> overview() {
        Map<String, Object> m = new LinkedHashMap<>();
        Runtime rt = Runtime.getRuntime();
        m.put("online", plugin.proxy().getPlayerCount());
        m.put("authenticated", plugin.auth().authenticatedCount());
        m.put("pendingAuth", plugin.auth().pendingCount());
        m.put("accounts", plugin.accounts().size());
        m.put("premiumAccounts", plugin.accounts().all().stream().filter(a -> a.premium).count());
        m.put("servers", plugin.proxy().getAllServers().size());
        m.put("uptime", Text.formatDuration((System.currentTimeMillis() - plugin.startedAt()) / 1000));
        m.put("memoryUsed", (rt.totalMemory() - rt.freeMemory()) / 1024 / 1024);
        m.put("memoryMax", rt.maxMemory() / 1024 / 1024);
        m.put("cpus", rt.availableProcessors());
        m.put("load", ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage());
        m.put("velocity", plugin.proxy().getVersion().getName() + " " + plugin.proxy().getVersion().getVersion());
        m.put("maintenance", plugin.config().getBoolean("maintenance.enabled", false));
        m.put("whitelist", plugin.whitelistConfig().getBoolean("enabled", false));
        m.put("versions", plugin.versionGuard().minName() + " - " + plugin.versionGuard().maxName());
        m.put("queues", queues());
        m.put("limbo", plugin.auth().limbo().map(s -> s.getServerInfo().getName()).orElse(null));
        m.put("limboEmbedded", plugin.limbo().isRunning());
        m.put("maintenanceStart", plugin.maintenance().startAt());
        m.put("maintenanceEnd", plugin.maintenance().endAt());
        m.put("attack", plugin.antiBot().attack());
        m.put("cps", plugin.antiBot().status().get("cps"));
        m.put("activeBans", plugin.punish().activeCount(Punishment.Type.BAN));
        m.put("activeMutes", plugin.punish().activeCount(Punishment.Type.MUTE));
        return m;
    }

    private Map<String, Object> profile(String name) {
        Account acc = plugin.accounts().get(name);
        java.util.Optional<Player> online = plugin.proxy().getPlayer(name);
        if (acc == null && online.isEmpty() && plugin.punish().history(name).isEmpty()) {
            throw new ApiError(404, Lang.t("Nie znam gracza ", "Unknown player ") + name);
        }
        String display = acc != null ? acc.name : online.map(Player::getUsername).orElse(name);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", display);

        long session = 0;
        if (online.isPresent()) {
            Player p = online.get();
            long start = plugin.tracker().sessionStart(p.getUniqueId());
            session = start > 0 ? System.currentTimeMillis() - start : 0;
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("server", p.getCurrentServer().map(s -> s.getServerInfo().getName()).orElse(null));
            o.put("ping", p.getPing());
            o.put("version", Versions.name(p.getProtocolVersion()));
            o.put("client", p.getClientBrand());
            o.put("premium", p.isOnlineMode());
            o.put("authenticated", plugin.auth().isAuthenticated(p));
            o.put("queue", plugin.queue().queueOf(p.getUniqueId()));
            o.put("position", plugin.queue().position(p.getUniqueId()));
            o.put("ip", p.getRemoteAddress().getAddress() == null ? null : p.getRemoteAddress().getAddress().getHostAddress());
            o.put("uuid", p.getUniqueId().toString());
            o.put("session", session);
            m.put("online", o);
        } else {
            m.put("online", null);
        }

        if (acc != null) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("premium", acc.premium);
            a.put("hasPassword", acc.hasPassword());
            a.put("premiumUuid", acc.premiumUuid);
            a.put("registeredAt", acc.registeredAt);
            a.put("registerIp", acc.registerIp);
            a.put("lastLogin", acc.lastLogin);
            a.put("lastQuit", acc.lastQuit);
            a.put("joins", acc.joins);
            a.put("lastServer", acc.lastServer);
            a.put("lastVersion", acc.lastVersion);
            a.put("lastClient", acc.lastClient);
            a.put("ipHistory", acc.ipHistory == null ? List.of() : acc.ipHistory);
            m.put("account", a);
            m.put("playtime", acc.playtime + session);
        } else {
            m.put("account", null);
            m.put("playtime", session);
        }

        // multikonta: inne konta, które grały z któregoś z tych samych adresów
        java.util.Set<String> ips = new java.util.HashSet<>();
        if (acc != null) {
            if (acc.ipHistory != null) ips.addAll(acc.ipHistory);
            if (acc.lastIp != null) ips.add(acc.lastIp);
            if (acc.registerIp != null) ips.add(acc.registerIp);
        }
        online.ifPresent(p -> {
            if (p.getRemoteAddress().getAddress() != null) ips.add(p.getRemoteAddress().getAddress().getHostAddress());
        });
        List<Map<String, Object>> alts = new ArrayList<>();
        if (!ips.isEmpty()) {
            for (Account other : plugin.accounts().all()) {
                if (other.name.equalsIgnoreCase(display)) continue;
                String shared = null;
                if (other.lastIp != null && ips.contains(other.lastIp)) shared = other.lastIp;
                else if (other.registerIp != null && ips.contains(other.registerIp)) shared = other.registerIp;
                else if (other.ipHistory != null) {
                    for (String ip : other.ipHistory) if (ips.contains(ip)) { shared = ip; break; }
                }
                if (shared == null) continue;
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("name", other.name);
                x.put("ip", shared);
                x.put("banned", plugin.punish().activeBan(other.name, null).isPresent());
                x.put("online", plugin.proxy().getPlayer(other.name).isPresent());
                alts.add(x);
                if (alts.size() >= 50) break;
            }
        }
        m.put("alts", alts);

        List<Map<String, Object>> pun = new ArrayList<>();
        for (Punishment p : plugin.punish().history(display)) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("id", p.id);
            x.put("type", p.type.name());
            x.put("ip", p.ip);
            x.put("reason", p.reason);
            x.put("operator", p.operator);
            x.put("created", p.created);
            x.put("expires", p.expires);
            x.put("active", p.isActive());
            x.put("revoked", p.revoked);
            pun.add(x);
        }
        m.put("punishments", pun);
        m.put("banned", plugin.punish().activeBan(display, null).isPresent());
        m.put("muted", plugin.punish().activeMute(display).isPresent());
        m.put("whitelisted", plugin.accessGuard().isWhitelisted(display));

        int[] px = plugin.welcomeTexts().faces().pixels(display, online.map(Player::getGameProfile).orElse(null));
        List<String> head = new ArrayList<>(64);
        for (int c : px) head.add(String.format(Locale.ROOT, "#%06x", c & 0xFFFFFF));
        m.put("head", head);
        return m;
    }

    private List<Map<String, Object>> queues() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (QueueManager.CategoryStatus s : plugin.queue().statuses()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.id());
            m.put("display", s.display());
            m.put("queued", s.queued());
            m.put("nodesOnline", s.nodesOnline());
            m.put("nodesTotal", s.nodesTotal());
            m.put("players", s.players());
            m.put("queuedNames", s.queuedNames());
            out.add(m);
        }
        return out;
    }

    private List<Map<String, Object>> servers() {
        List<Map<String, Object>> out = new ArrayList<>();
        List<RegisteredServer> all = new ArrayList<>(plugin.proxy().getAllServers());
        all.sort(Comparator.comparing(s -> s.getServerInfo().getName().toLowerCase(Locale.ROOT)));
        for (RegisteredServer s : all) {
            String name = s.getServerInfo().getName();
            InetSocketAddress a = s.getServerInfo().getAddress();
            QueueCategory cat = plugin.queue().categoryOfServer(name);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", name);
            m.put("address", a.getHostString() + ":" + a.getPort());
            m.put("players", s.getPlayersConnected().size());
            m.put("online", plugin.queue().isOnline(name));
            m.put("managed", plugin.servers().isManaged(name));
            m.put("category", cat == null ? null : cat.id);
            m.put("limbo", plugin.auth().isLimbo(s));
            out.add(m);
        }
        return out;
    }

    private List<Map<String, Object>> players() {
        List<Map<String, Object>> out = new ArrayList<>();
        QueueManager q = plugin.queue();
        List<Player> all = new ArrayList<>(plugin.proxy().getAllPlayers());
        all.sort(Comparator.comparing(p -> p.getUsername().toLowerCase(Locale.ROOT)));
        for (Player p : all) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", p.getUsername());
            m.put("uuid", p.getUniqueId().toString());
            m.put("server", p.getCurrentServer().map(ServerConnection::getServerInfo).map(i -> i.getName()).orElse(null));
            m.put("premium", p.isOnlineMode());
            m.put("authenticated", plugin.auth().isAuthenticated(p));
            m.put("ping", p.getPing());
            m.put("version", Versions.name(p.getProtocolVersion()));
            m.put("queue", q.queueOf(p.getUniqueId()));
            m.put("position", q.position(p.getUniqueId()));
            m.put("ip", p.getRemoteAddress().getAddress() == null ? null : p.getRemoteAddress().getAddress().getHostAddress());
            out.add(m);
        }
        return out;
    }

    private List<Map<String, Object>> accounts(String query) {
        String q = query.toLowerCase(Locale.ROOT).trim();
        List<Account> list = new ArrayList<>();
        for (Account a : plugin.accounts().all()) {
            if (q.isEmpty() || a.name.toLowerCase(Locale.ROOT).contains(q)
                    || (a.lastIp != null && a.lastIp.contains(q))) list.add(a);
        }
        list.sort(Comparator.comparingLong((Account a) -> a.lastLogin).reversed());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Account a : list.subList(0, Math.min(200, list.size()))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", a.name);
            m.put("premium", a.premium);
            m.put("hasPassword", a.hasPassword());
            m.put("registerIp", a.registerIp);
            m.put("lastIp", a.lastIp);
            m.put("registeredAt", a.registeredAt);
            m.put("lastLogin", a.lastLogin);
            m.put("online", plugin.proxy().getPlayer(a.name).isPresent());
            out.add(m);
        }
        return out;
    }

    // ================================================================== narzędzia HTTP

    private Map<String, Object> body(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n, total = 0;
            while ((n = in.read(chunk)) != -1) {
                total += n;
                if (total > MAX_BODY) throw new ApiError(413, Lang.t("Za duże żądanie", "Request too large"));
                buf.write(chunk, 0, n);
            }
            String s = buf.toString(StandardCharsets.UTF_8);
            if (s.isBlank()) return new LinkedHashMap<>();
            JsonElement el = JsonParser.parseString(s);
            if (!el.isJsonObject()) throw new ApiError(400, Lang.t("Oczekiwano obiektu JSON", "Expected a JSON object"));
            return jsonToMap(el.getAsJsonObject());
        } catch (com.google.gson.JsonParseException e) {
            throw new ApiError(400, Lang.t("Nieprawidłowy JSON", "Invalid JSON"));
        }
    }

    private static Map<String, Object> jsonToMap(JsonObject o) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : o.entrySet()) out.put(e.getKey(), fromJson(e.getValue()));
        return out;
    }

    private static Object fromJson(JsonElement e) {
        if (e == null || e.isJsonNull()) return null;
        if (e.isJsonObject()) return jsonToMap(e.getAsJsonObject());
        if (e.isJsonArray()) {
            List<Object> l = new ArrayList<>();
            for (JsonElement x : e.getAsJsonArray()) l.add(fromJson(x));
            return l;
        }
        var p = e.getAsJsonPrimitive();
        if (p.isBoolean()) return p.getAsBoolean();
        if (p.isNumber()) {
            double d = p.getAsDouble();
            if (d == Math.rint(d) && !Double.isInfinite(d) && Math.abs(d) < 1e15) {
                long l = (long) d;
                if (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) return (int) l;
                return l;
            }
            return d;
        }
        return p.getAsString();
    }

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> out = new LinkedHashMap<>();
        String q = ex.getRequestURI().getRawQuery();
        if (q == null) return out;
        for (String pair : q.split("&")) {
            int i = pair.indexOf('=');
            if (i < 0) out.put(decode(pair), "");
            else out.put(decode(pair.substring(0, i)), decode(pair.substring(i + 1)));
        }
        return out;
    }

    private static String decode(String s) {
        return URLDecoder.decode(s, StandardCharsets.UTF_8);
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private void json(HttpExchange ex, int code, Object body) throws IOException {
        sendText(ex, code, "application/json; charset=utf-8", gson.toJson(body));
    }

    private void safeJson(HttpExchange ex, int code, Object body) {
        try {
            json(ex, code, body);
        } catch (IOException ignored) {
        }
    }

    private static void redirect(HttpExchange ex, String to) throws IOException {
        ex.getResponseHeaders().set("Location", to);
        ex.sendResponseHeaders(302, -1);
    }

    private static void sendText(HttpExchange ex, int code, String type, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(code, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        }
    }
}
