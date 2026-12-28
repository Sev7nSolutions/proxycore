package dev.sev7ndev.proxycore.limbo;

import dev.sev7ndev.proxycore.util.Lang;

import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.scheduler.ScheduledTask;
import dev.sev7ndev.proxycore.ProxyCore;
import dev.sev7ndev.proxycore.config.YamlConfig;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class EmbeddedLimbo {

    private static final String RESOURCE = "/proxycore/limbo/NanoLimbo.bin"; // .bin so shadow does not unpack it

    private final ProxyCore plugin;
    private URLClassLoader loader;
    private Object server;
    private Class<?> serverClass;
    private ScheduledTask keepAlive;
    private String registeredName;
    private ServerInfo replaced;
    private int port;
    private String appliedFingerprint = "";
    private String lastError;

    public EmbeddedLimbo(ProxyCore plugin) {
        this.plugin = plugin;
    }

    private YamlConfig cfg() {
        return plugin.limboConfig();
    }

    public synchronized boolean isRunning() {
        return server != null;
    }

    public synchronized int port() {
        return port;
    }

    public synchronized String serverName() {
        return registeredName;
    }

    public synchronized String lastError() {
        return lastError;
    }

    public synchronized int connections() {
        if (server == null) return 0;
        try {
            Object c = serverClass.getMethod("getConnections").invoke(server);
            return (int) c.getClass().getMethod("getCount").invoke(c);
        } catch (Exception e) {
            return 0;
        }
    }

    public synchronized void apply() {
        boolean enabled = cfg().getBoolean("enabled", true);
        String fingerprint = enabled ? fingerprint() : "";
        if (fingerprint.equals(appliedFingerprint) && (enabled == (server != null))) return;
        stop();
        appliedFingerprint = fingerprint;
        if (enabled) start();
    }

    private String fingerprint() {
        return String.valueOf(cfg().snapshot()) + "|" + plugin.authConfig().getString("limbo-server", "limbo");
    }

    private void start() {
        lastError = null;
        try {
            Path dir = plugin.dataDir().resolve("limbo");
            Files.createDirectories(dir);
            Path jar = dir.resolve("NanoLimbo.jar");
            extractJar(jar);

            port = cfg().getInt("port", 0);
            if (port <= 0) port = freePort();
            writeSettings(dir.resolve("settings.yml"));

            loader = new URLClassLoader("MineVelocity-Limbo", new URL[]{jar.toUri().toURL()},
                    ClassLoader.getPlatformClassLoader());
            ClassLoader previous = Thread.currentThread().getContextClassLoader();
            Thread.currentThread().setContextClassLoader(loader);
            try {
                boot(dir);
            } finally {
                Thread.currentThread().setContextClassLoader(previous);
            }
            register();
            plugin.logger().info(Lang.t("Wbudowane limbo działa na 127.0.0.1:{} jako serwer '{}'.", "Built-in limbo running on 127.0.0.1:{} as server '{}'."), port, registeredName);
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            plugin.logger().error(Lang.t("Nie udało się uruchomić wbudowanego limbo", "Could not start the built-in limbo"), t);
            stop();
        }
    }

    private void boot(Path dir) throws Exception {
        serverClass = loader.loadClass("ua.nanit.limbo.server.LimboServer");
        Class<?> configClass = loader.loadClass("ua.nanit.limbo.configuration.LimboConfig");
        Class<?> handlerClass = loader.loadClass("ua.nanit.limbo.connection.PacketHandler");
        Class<?> dimensionsClass = loader.loadClass("ua.nanit.limbo.world.DimensionRegistry");
        Class<?> connectionsClass = loader.loadClass("ua.nanit.limbo.server.Connections");
        Class<?> snapshotsClass = loader.loadClass("ua.nanit.limbo.connection.PacketSnapshots");
        Class<?> logClass = loader.loadClass("ua.nanit.limbo.server.Log");

        Object srv = serverClass.getConstructor().newInstance();
        Object config = configClass.getConstructor(Path.class).newInstance(dir);
        configClass.getMethod("load").invoke(config);
        setField(srv, "config", config);

        Method setLevel = logClass.getDeclaredMethod("setLevel", int.class);
        setLevel.setAccessible(true);
        setLevel.invoke(null, cfg().getInt("debug-level", 1));

        setField(srv, "packetHandler", handlerClass.getConstructor(serverClass).newInstance(srv));
        Object dimensions = dimensionsClass.getConstructor(serverClass).newInstance(srv);
        dimensionsClass.getMethod("load").invoke(dimensions);
        setField(srv, "dimensionRegistry", dimensions);
        setField(srv, "connections", connectionsClass.getConstructor(configClass).newInstance(config));
        snapshotsClass.getMethod("initPackets", serverClass).invoke(null, srv);

        Method bootstrap = serverClass.getDeclaredMethod("startBootstrap");
        bootstrap.setAccessible(true);
        bootstrap.invoke(srv);
        server = srv;

        Method broadcast = serverClass.getDeclaredMethod("broadcastKeepAlive");
        broadcast.setAccessible(true);
        keepAlive = plugin.proxy().getScheduler().buildTask(plugin, () -> {
            try {
                broadcast.invoke(srv);
            } catch (Exception ignored) {
            }
        }).repeat(5, TimeUnit.SECONDS).schedule();
    }

    private void setField(Object target, String name, Object value) throws Exception {
        Field f = serverClass.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private void register() {
        String name = plugin.authConfig().getString("limbo-server", "limbo");
        Optional<RegisteredServer> existing = plugin.proxy().getServer(name);
        if (existing.isPresent()) {
            replaced = existing.get().getServerInfo();
            plugin.proxy().unregisterServer(replaced);
            plugin.logger().info(Lang.t("Serwer '{}' z velocity.toml zastąpiony wbudowanym limbo.", "Server '{}' from velocity.toml replaced with the built-in limbo."), name);
        }
        plugin.proxy().registerServer(new ServerInfo(name, new InetSocketAddress("127.0.0.1", port)));
        registeredName = name;
    }

    public synchronized void stop() {
        if (keepAlive != null) {
            keepAlive.cancel();
            keepAlive = null;
        }
        if (registeredName != null) {
            plugin.proxy().getServer(registeredName).ifPresent(s -> plugin.proxy().unregisterServer(s.getServerInfo()));
            if (replaced != null) plugin.proxy().registerServer(replaced);
            registeredName = null;
            replaced = null;
        }
        if (server != null) {
            try {
                Method stop = serverClass.getDeclaredMethod("stop");
                stop.setAccessible(true);
                stop.invoke(server);
            } catch (Exception e) {
                plugin.logger().warn(Lang.t("Błąd przy zatrzymywaniu limbo: {}", "Error while stopping limbo: {}"), e.getMessage());
            }
            server = null;
        }
        if (loader != null) {
            try {
                loader.close();
            } catch (IOException ignored) {
            }
            loader = null;
        }
    }

    // ================================================================== pliki

    private void extractJar(Path target) throws IOException {
        try (InputStream in = EmbeddedLimbo.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IOException(Lang.t("Brak ", "Missing ") + RESOURCE + Lang.t(" w jarze pluginu", " in the plugin jar"));
            byte[] bytes = in.readAllBytes();
            if (Files.exists(target) && Files.size(target) == bytes.length) return;
            Path tmp = target.resolveSibling("NanoLimbo.jar.tmp");
            Files.write(tmp, bytes);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0, 0, java.net.InetAddress.getLoopbackAddress())) {
            return s.getLocalPort();
        }
    }

    private void writeSettings(Path file) throws IOException {
        YamlConfig c = cfg();
        String[] fw = forwarding();
        StringBuilder y = new StringBuilder();
        y.append(Lang.t("# Plik generowany automatycznie przez MineVelocity — zmieniaj limbo.yml lub panel WWW.\n",
                "# Generated automatically by MineVelocity — change limbo.yml or the web panel instead.\n"));
        y.append("bind:\n  ip: \"127.0.0.1\"\n  port: ").append(port).append('\n');
        y.append("maxPlayers: ").append(c.getInt("max-players", -1)).append('\n');
        y.append("ping:\n  description: \"Limbo\"\n  version: \"Limbo\"\n  protocol: -1\n");
        y.append("dimension: ").append(c.getString("dimension", "THE_END")).append('\n');
        y.append("playerList:\n  enable: ").append(c.getBoolean("player-list.enabled", true))
                .append("\n  username: ").append(q(c.getString("player-list.name", "Logowanie"))).append('\n');
        y.append("headerAndFooter:\n  enable: ").append(c.getBoolean("tab.enabled", true))
                .append("\n  header: ").append(q(c.getString("tab.header", "")))
                .append("\n  footer: ").append(q(c.getString("tab.footer", ""))).append('\n');
        y.append("gameMode: ").append(c.getInt("game-mode", 3)).append('\n');
        y.append("secureProfile: false\n");
        y.append("brandName:\n  enable: true\n  content: ").append(q(c.getString("brand", "MineVelocity"))).append('\n');
        y.append("joinMessage:\n  enable: false\n  text: \"\"\n");
        y.append("bossBar:\n  enable: false\n  text: \"\"\n  health: 1.0\n  color: GREEN\n  division: SOLID\n");
        y.append("actionBar:\n  enable: false\n  text: \"\"\n");
        y.append("title:\n  enable: false\n  title: \"\"\n  subtitle: \"\"\n  fadeIn: 10\n  stay: 100\n  fadeOut: 10\n");
        y.append("infoForwarding:\n  type: ").append(fw[0]).append("\n  secret: ").append(q(fw[1]))
                .append("\n  tokens:\n  - ").append(q(fw[1])).append('\n');
        y.append("readTimeout: 30000\nlogPlayersIp: false\ndebugLevel: ").append(c.getInt("debug-level", 1)).append('\n');
        y.append("netty:\n  transportType: NIO\n  threads:\n    bossGroup: 1\n    workerGroup: ")
                .append(Math.max(1, c.getInt("worker-threads", 2))).append('\n');
        y.append("traffic:\n  enable: true\n  maxPacketSize: 8192\n  interval: 7.0\n  maxPacketRate: 500.0\n  maxPacketBytesRate: 2048.0\n");
        Files.writeString(file, y.toString(), StandardCharsets.UTF_8);
    }

    private static String q(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private String[] forwarding() {
        String mode = "NONE";
        String secretFile = "forwarding.secret";
        Path toml = Path.of("velocity.toml");
        try {
            if (Files.exists(toml)) {
                String t = Files.readString(toml, StandardCharsets.UTF_8);
                Matcher m = Pattern.compile("(?m)^\\s*player-info-forwarding-mode\\s*=\\s*\"([^\"]*)\"").matcher(t);
                if (m.find()) mode = m.group(1).trim().toUpperCase();
                Matcher f = Pattern.compile("(?m)^\\s*forwarding-secret-file\\s*=\\s*\"([^\"]*)\"").matcher(t);
                if (f.find() && !f.group(1).isBlank()) secretFile = f.group(1).trim();
            }
        } catch (IOException ignored) {
        }
        String secret = System.getenv("VELOCITY_FORWARDING_SECRET");
        if (secret == null || secret.isBlank()) {
            try {
                Path p = Path.of(secretFile);
                secret = Files.exists(p) ? Files.readString(p, StandardCharsets.UTF_8).trim() : "";
            } catch (IOException e) {
                secret = "";
            }
        }
        String type = switch (mode) {
            case "MODERN" -> "MODERN";
            case "LEGACY" -> "LEGACY";
            case "BUNGEEGUARD" -> "BUNGEE_GUARD";
            default -> "NONE";
        };
        if (!type.equals("NONE") && !type.equals("LEGACY") && secret.isBlank()) {
            plugin.logger().warn(Lang.t("Nie znaleziono sekretu forwardingu ({}), limbo może odrzucać graczy.", "Forwarding secret not found ({}), limbo may reject players."), secretFile);
        }
        return new String[]{type, secret};
    }

    public synchronized Map<String, Object> status() {
        java.util.LinkedHashMap<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("enabled", cfg().getBoolean("enabled", true));
        m.put("running", server != null);
        m.put("server", registeredName);
        m.put("port", server != null ? port : null);
        m.put("connections", connections());
        m.put("error", lastError);
        return m;
    }
}
