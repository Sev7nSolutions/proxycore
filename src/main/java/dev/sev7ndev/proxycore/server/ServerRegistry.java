package dev.sev7ndev.proxycore.server;

import dev.sev7ndev.proxycore.util.Lang;

import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import dev.sev7ndev.proxycore.ProxyCore;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

public final class ServerRegistry {

    public static final Pattern NAME = Pattern.compile("^[a-zA-Z0-9_-]{1,32}$");

    private final ProxyCore plugin;
    private final Set<String> managed = new HashSet<>();

    public ServerRegistry(ProxyCore plugin) {
        this.plugin = plugin;
    }

    public synchronized void sync() {
        Map<String, Object> section = plugin.config().getSection("servers");
        Set<String> wanted = new HashSet<>();
        for (Map.Entry<String, Object> e : section.entrySet()) {
            String name = e.getKey();
            if (!NAME.matcher(name).matches()) {
                plugin.logger().warn(Lang.t("Nieprawidłowa nazwa serwera w config.yml: {}", "Invalid server name in config.yml: {}"), name);
                continue;
            }
            try {
                registerInternal(name, String.valueOf(e.getValue()));
                wanted.add(name.toLowerCase());
            } catch (IllegalArgumentException ex) {
                plugin.logger().warn(Lang.t("Nieprawidłowy adres serwera {}: {}", "Invalid server address {}: {}"), name, e.getValue());
            }
        }
        for (String old : new HashSet<>(managed)) {
            if (!wanted.contains(old)) {
                plugin.proxy().getServer(old).ifPresent(s -> plugin.proxy().unregisterServer(s.getServerInfo()));
                managed.remove(old);
            }
        }
    }

    private void registerInternal(String name, String address) {
        InetSocketAddress addr = parseAddress(address);
        Optional<RegisteredServer> existing = plugin.proxy().getServer(name);
        if (existing.isPresent()) {
            InetSocketAddress cur = existing.get().getServerInfo().getAddress();
            if (cur.getHostString().equalsIgnoreCase(addr.getHostString()) && cur.getPort() == addr.getPort()) {
                managed.add(name.toLowerCase());
                return;
            }
            plugin.proxy().unregisterServer(existing.get().getServerInfo());
        }
        plugin.proxy().registerServer(new ServerInfo(name, addr));
        managed.add(name.toLowerCase());
    }

    public synchronized void add(String name, String address) throws IOException {
        if (!NAME.matcher(name).matches()) throw new IllegalArgumentException(Lang.t("Nazwa może zawierać tylko litery, cyfry, - i _", "The name can only contain letters, digits, - and _"));
        parseAddress(address);
        if (plugin.proxy().getServer(name).isPresent() && !isManaged(name)) {
            throw new IllegalArgumentException(Lang.t("Serwer o tej nazwie jest już w velocity.toml", "A server with this name is already in velocity.toml"));
        }
        plugin.config().set("servers." + name, address.trim());
        plugin.config().save();
        registerInternal(name, address);
    }

    public synchronized void remove(String name) throws IOException {
        if (!isManaged(name)) throw new IllegalArgumentException(Lang.t("Ten serwer jest zdefiniowany w velocity.toml — usuń go tam.", "This server is defined in velocity.toml — remove it there."));
        Map<String, Object> section = plugin.config().getSection("servers");
        section.keySet().removeIf(k -> k.equalsIgnoreCase(name));
        plugin.config().set("servers", section);
        plugin.config().save();
        plugin.proxy().getServer(name).ifPresent(s -> plugin.proxy().unregisterServer(s.getServerInfo()));
        managed.remove(name.toLowerCase());
    }

    public synchronized boolean isManaged(String name) {
        return managed.contains(name.toLowerCase());
    }

    public static InetSocketAddress parseAddress(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) throw new IllegalArgumentException(Lang.t("Pusty adres", "Empty address"));
        String host = s;
        int port = 25565;
        int idx = s.lastIndexOf(':');
        if (idx > 0 && s.indexOf(':') == idx) {
            host = s.substring(0, idx);
            try {
                port = Integer.parseInt(s.substring(idx + 1));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(Lang.t("Nieprawidłowy port", "Invalid port"));
            }
        }
        if (port < 1 || port > 65535) throw new IllegalArgumentException(Lang.t("Nieprawidłowy port", "Invalid port"));
        return InetSocketAddress.createUnresolved(host, port);
    }
}
