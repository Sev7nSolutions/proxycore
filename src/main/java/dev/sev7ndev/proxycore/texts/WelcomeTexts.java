package dev.sev7ndev.proxycore.texts;

import dev.sev7ndev.proxycore.util.Lang;

import com.velocitypowered.api.proxy.Player;
import dev.sev7ndev.proxycore.ProxyCore;
import dev.sev7ndev.proxycore.util.McFont;
import dev.sev7ndev.proxycore.util.Text;
import net.kyori.adventure.text.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public final class WelcomeTexts {

    public static final Pattern FILE_NAME = Pattern.compile("^[a-zA-Z0-9_-]{1,48}\\.txt$");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

    private final ProxyCore plugin;
    private final SkinFace faces;

    public WelcomeTexts(ProxyCore plugin) {
        this.plugin = plugin;
        this.faces = new SkinFace(plugin);
    }

    public SkinFace faces() {
        return faces;
    }

    public Path dir() {
        return plugin.dataDir().resolve("texts");
    }

    public void ensureDefaults() {
        try {
            Files.createDirectories(dir());
            Path welcome = dir().resolve("welcome.txt");
            if (!Files.exists(welcome)) {
                try (InputStream in = WelcomeTexts.class.getResourceAsStream(dev.sev7ndev.proxycore.util.Lang.res("texts/welcome.txt"))) {
                    if (in != null) Files.copy(in, welcome);
                }
            }
        } catch (IOException e) {
            plugin.logger().warn(Lang.t("Nie można utworzyć folderu texts/", "Cannot create the texts/ folder"), e);
        }
    }

    public void send(Player p) {
        var c = plugin.config();
        if (!c.getBoolean("after-login.enabled", true)) return;
        long delay = Math.max(0, c.getLong("after-login.delay-ms", 750));
        List<String> files = c.getStringList("after-login.files");
        plugin.proxy().getScheduler().buildTask(plugin, () -> {
            if (!p.isActive()) return;
            String[] head = null;
            for (String f : files) {
                List<String> lines = readLines(f);
                if (head == null && lines.stream().anyMatch(l -> l.contains("{head:"))) {
                    // twarz ze skina gracza (pobierana raz, potem z pamięci)
                    head = faces.rows(p);
                }
                for (String line : render(lines, head,
                        "player", p.getUsername(),
                        "online", plugin.proxy().getPlayerCount(),
                        "date", LocalDateTime.now().format(DATE),
                        "prefix", plugin.messages().prefix())) {
                    p.sendMessage(line.isEmpty() ? Component.empty() : Text.mm(line));
                }
            }
        }).delay(delay, TimeUnit.MILLISECONDS).schedule();
    }

    public static List<String> render(List<String> raw, String[] head, Object... kv) {
        List<String> lines = new ArrayList<>();
        for (String line : raw) {
            if (line.startsWith("#")) continue;
            lines.add(Text.apply(line, kv));
        }
        int column = 0;
        int[] widths = new int[lines.size()];
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            int idx = line.indexOf("{pad}");
            if (idx < 0) {
                widths[i] = -1;
                continue;
            }
            widths[i] = McFont.width(Text.mm(stripHeads(line.substring(0, idx))));
            column = Math.max(column, widths[i]);
        }
        column += 12; // odstęp między tekstem a głową
        String[] face = head == null ? SkinFace.steveRows() : head;
        List<String> out = new ArrayList<>(lines.size());
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (widths[i] >= 0) line = line.replaceFirst("\\{pad}", java.util.regex.Matcher.quoteReplacement(McFont.pad(column - widths[i])));
            for (int r = 0; r < 8; r++) line = line.replace("{head:" + r + "}", face[r]);
            out.add(line);
        }
        return out;
    }

    private static String stripHeads(String s) {
        for (int r = 0; r < 8; r++) s = s.replace("{head:" + r + "}", "");
        return s;
    }

    public List<String> readLines(String file) {
        if (!FILE_NAME.matcher(file).matches()) return List.of();
        Path p = dir().resolve(file);
        try {
            return Files.exists(p) ? Files.readAllLines(p, StandardCharsets.UTF_8) : List.of();
        } catch (IOException e) {
            plugin.logger().warn(Lang.t("Nie można odczytać {}", "Cannot read {}"), p, e);
            return List.of();
        }
    }

    public List<String> list() {
        List<String> out = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir(), "*.txt")) {
            for (Path p : ds) out.add(p.getFileName().toString());
        } catch (IOException ignored) {
        }
        out.sort(String::compareToIgnoreCase);
        return out;
    }

    public String read(String file) {
        return String.join("\n", readLines(file));
    }

    public void write(String file, String content) throws IOException {
        if (!FILE_NAME.matcher(file).matches()) throw new IllegalArgumentException(Lang.t("Nieprawidłowa nazwa pliku (a-z, 0-9, -, _ i .txt)", "Invalid file name (a-z, 0-9, -, _ and .txt)"));
        Files.createDirectories(dir());
        Files.writeString(dir().resolve(file), content.replace("\r\n", "\n"), StandardCharsets.UTF_8);
    }

    public boolean delete(String file) throws IOException {
        if (!FILE_NAME.matcher(file).matches()) throw new IllegalArgumentException(Lang.t("Nieprawidłowa nazwa pliku", "Invalid file name"));
        return Files.deleteIfExists(dir().resolve(file));
    }
}
