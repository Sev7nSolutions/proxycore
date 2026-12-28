package dev.sev7ndev.proxycore.auth;

import dev.sev7ndev.proxycore.util.Lang;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.sev7ndev.proxycore.ProxyCore;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class PremiumResolver {

    public enum Status { PREMIUM, CRACKED, ERROR }

    public record Result(Status status, UUID uuid, String provider) {
    }

    public enum Provider {
        MOJANG("https://api.mojang.com/users/profiles/minecraft/{name}", "Oficjalne API Mojang"),
        MINECRAFT_SERVICES("https://api.minecraftservices.com/minecraft/profile/lookup/name/{name}", "Oficjalne Minecraft Services"),
        MINETOOLS("https://api.minetools.eu/uuid/{name}", "api.minetools.eu (cache)"),
        ASHCON("https://api.ashcon.app/mojang/v2/user/{name}", "api.ashcon.app"),
        PLAYERDB("https://playerdb.co/api/player/minecraft/{name}", "playerdb.co"),
        CUSTOM(null, Lang.t("Własny adres (premium.custom-url)", "Custom address (premium.custom-url)"));

        public final String url;
        public final String description;

        Provider(String url, String description) {
            this.url = url;
            this.description = description;
        }
    }

    private record Cached(Result result, long expires) {
    }

    private final ProxyCore plugin;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public PremiumResolver(ProxyCore plugin) {
        this.plugin = plugin;
    }

    public void clearCache() {
        cache.clear();
    }

    public Result lookup(String name) {
        String key = name.toLowerCase(Locale.ROOT);
        Cached c = cache.get(key);
        long now = System.currentTimeMillis();
        if (c != null && c.expires > now) return c.result;

        List<String> providers = plugin.authConfig().getStringList("premium.providers");
        if (providers.isEmpty()) providers = List.of("MOJANG");
        for (String id : providers) {
            Provider provider;
            try {
                provider = Provider.valueOf(id.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                plugin.logger().warn(Lang.t("Nieznany provider premium: {}", "Unknown premium provider: {}"), id);
                continue;
            }
            Result r = query(provider, name);
            if (r.status != Status.ERROR) {
                long ttl = plugin.authConfig().getLong("premium.cache-minutes", 30) * 60_000L;
                cache.put(key, new Cached(r, now + ttl));
                return r;
            }
            plugin.logger().warn(Lang.t("Provider {} nie odpowiedział poprawnie dla {}, próbuję następnego…", "Provider {} gave no valid answer for {}, trying the next one…"), provider, name);
        }
        return new Result(Status.ERROR, null, "none");
    }

    private Result query(Provider provider, String name) {
        String template = provider == Provider.CUSTOM
                ? plugin.authConfig().getString("premium.custom-url", "")
                : provider.url;
        if (template == null || template.isBlank()) return error(provider);
        try {
            URI uri = URI.create(template.replace("{name}", URLEncoder.encode(name, StandardCharsets.UTF_8)));
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofMillis(plugin.authConfig().getLong("premium.timeout-ms", 3000)))
                    .header("User-Agent", "MineVelocity/1.0")
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            int code = res.statusCode();
            String body = res.body() == null ? "" : res.body();
            switch (provider) {
                case MINETOOLS -> {
                    if (code != 200) return error(provider);
                    JsonObject o = json(body);
                    if (o == null) return error(provider);
                    UUID id = uuidFrom(o, "id");
                    if (id != null) return new Result(Status.PREMIUM, id, provider.name());
                    if ("ERR".equalsIgnoreCase(str(o, "status"))) return cracked(provider);
                    return error(provider);
                }
                case PLAYERDB -> {
                    JsonObject o = json(body);
                    if (o == null) return error(provider);
                    if (o.has("success") && o.get("success").getAsBoolean()) {
                        UUID id = null;
                        if (o.has("data") && o.get("data").isJsonObject()) {
                            JsonObject data = o.getAsJsonObject("data");
                            if (data.has("player") && data.get("player").isJsonObject()) {
                                id = uuidFrom(data.getAsJsonObject("player"), "id");
                            }
                        }
                        return new Result(Status.PREMIUM, id, provider.name());
                    }
                    String c = str(o, "code");
                    if (c != null && (c.contains("invalid_username") || c.contains("not_found") || c.contains("not.found"))) {
                        return cracked(provider);
                    }
                    return error(provider);
                }
                default -> {
                    if (code == 200) {
                        JsonObject o = json(body);
                        UUID id = o == null ? null : uuidFrom(o, "id", "uuid");
                        return new Result(Status.PREMIUM, id, provider.name());
                    }
                    if (code == 204 || code == 404) return cracked(provider);
                    if (code == 400 && provider != Provider.CUSTOM) return cracked(provider);
                    return error(provider);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return error(provider);
        } catch (Exception e) {
            return error(provider);
        }
    }

    private static Result error(Provider p) {
        return new Result(Status.ERROR, null, p.name());
    }

    private static Result cracked(Provider p) {
        return new Result(Status.CRACKED, null, p.name());
    }

    private static JsonObject json(String body) {
        try {
            JsonElement e = JsonParser.parseString(body);
            return e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : null;
    }

    private static UUID uuidFrom(JsonObject o, String... keys) {
        for (String k : keys) {
            String v = str(o, k);
            if (v == null) continue;
            UUID id = parseUuid(v);
            if (id != null) return id;
        }
        return null;
    }

    public static UUID parseUuid(String s) {
        String v = s.replace("-", "").trim();
        if (v.length() != 32) return null;
        try {
            return UUID.fromString(v.substring(0, 8) + "-" + v.substring(8, 12) + "-" + v.substring(12, 16)
                    + "-" + v.substring(16, 20) + "-" + v.substring(20));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }
}
