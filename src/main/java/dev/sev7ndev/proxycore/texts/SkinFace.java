package dev.sev7ndev.proxycore.texts;

import dev.sev7ndev.proxycore.util.Lang;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.util.GameProfile;
import dev.sev7ndev.proxycore.ProxyCore;
import dev.sev7ndev.proxycore.auth.PremiumResolver;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class SkinFace {

    private static final String PIXEL = "█";
    private static final long CACHE_MS = 60 * 60_000L;

    private static final int[] STEVE;

    static {
        int h = 0x2C1E0E, s = 0xB78272, w = 0xFFFFFF, b = 0x523D89, n = 0x946B55, m = 0x6A4030;
        STEVE = new int[]{
                h, h, h, h, h, h, h, h,
                h, h, h, h, h, h, h, h,
                h, s, s, s, s, s, s, h,
                s, s, s, s, s, s, s, s,
                s, w, b, s, s, b, w, s,
                s, s, s, n, n, s, s, s,
                s, s, m, s, s, m, s, s,
                s, s, m, m, m, m, s, s,
        };
    }

    private record Cached(int[] pixels, long until) {
    }

    private final ProxyCore plugin;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public SkinFace(ProxyCore plugin) {
        this.plugin = plugin;
    }

    public String[] rows(Player p) {
        return toRows(pixels(p));
    }

    public static String[] steveRows() {
        return toRows(STEVE);
    }

    private static String[] toRows(int[] px) {
        String[] out = new String[8];
        for (int y = 0; y < 8; y++) {
            StringBuilder sb = new StringBuilder();
            int last = -1;
            for (int x = 0; x < 8; x++) {
                int c = px[y * 8 + x] & 0xFFFFFF;
                if (c != last) {
                    sb.append(String.format(Locale.ROOT, "<#%06x>", c));
                    last = c;
                }
                sb.append(PIXEL);
            }
            sb.append("<reset>");
            out[y] = sb.toString();
        }
        return out;
    }

    private int[] pixels(Player p) {
        return pixels(p.getUsername(), p.getGameProfile());
    }

    public int[] pixels(String name, GameProfile profile) {
        String key = name.toLowerCase(Locale.ROOT);
        Cached c = cache.get(key);
        long now = System.currentTimeMillis();
        if (c != null && c.until > now) return c.pixels;
        int[] px = null;
        try {
            String url = profile == null ? null : skinUrlFromProfile(profile);
            if (url == null) url = skinUrlByName(name);
            if (url != null) px = download(url);
        } catch (Exception e) {
            plugin.logger().debug(Lang.t("Nie udało się pobrać skina {}: {}", "Could not download the skin of {}: {}"), name, e.getMessage());
        }
        if (px == null) px = STEVE;
        cache.put(key, new Cached(px, now + CACHE_MS));
        return px;
    }

    private static String skinUrlFromProfile(GameProfile profile) {
        for (GameProfile.Property prop : profile.getProperties()) {
            if ("textures".equals(prop.getName())) return skinUrlFromTextures(prop.getValue());
        }
        return null;
    }

    private static String skinUrlFromTextures(String base64) {
        try {
            String json = new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            JsonObject skin = o.getAsJsonObject("textures").getAsJsonObject("SKIN");
            return skin == null ? null : skin.get("url").getAsString();
        } catch (Exception e) {
            return null;
        }
    }

    private String skinUrlByName(String name) throws Exception {
        PremiumResolver.Result r = plugin.resolver().lookup(name);
        if (r.status() != PremiumResolver.Status.PREMIUM || r.uuid() == null) return null;
        UUID id = r.uuid();
        HttpRequest req = HttpRequest.newBuilder(URI.create(
                        "https://sessionserver.mojang.com/session/minecraft/profile/" + id.toString().replace("-", "")))
                .timeout(Duration.ofSeconds(4)).GET().build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) return null;
        JsonObject o = JsonParser.parseString(res.body()).getAsJsonObject();
        for (var el : o.getAsJsonArray("properties")) {
            JsonObject prop = el.getAsJsonObject();
            if ("textures".equals(prop.get("name").getAsString())) return skinUrlFromTextures(prop.get("value").getAsString());
        }
        return null;
    }

    private int[] download(String url) throws Exception {
        if (url.startsWith("http://")) url = "https://" + url.substring(7);
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(4)).GET().build();
        HttpResponse<byte[]> res = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        if (res.statusCode() != 200) return null;
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(res.body()));
        if (img == null || img.getWidth() < 64) return null;
        int[] px = new int[64];
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                int base = img.getRGB(8 + x, 8 + y);
                int hat = img.getRGB(40 + x, 8 + y);
                int alpha = (hat >>> 24) & 0xFF;
                px[y * 8 + x] = alpha > 127 ? hat : base;
            }
        }
        return px;
    }
}
