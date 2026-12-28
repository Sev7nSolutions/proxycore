package dev.sev7ndev.proxycore.config;

import dev.sev7ndev.proxycore.util.Lang;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class YamlConfig {

    public static final String RES = "/proxycore/";

    private static final String HEADER = Lang.t(
            "# MineVelocity by sev7ndev — ten plik możesz edytować ręcznie lub w panelu WWW.\n",
            "# MineVelocity by sev7ndev — edit this file by hand or in the web panel.\n");

    private final Path file;
    private final String resource;
    private final Set<String> freeSections;
    private Map<String, Object> data = new LinkedHashMap<>();

    public YamlConfig(Path file, String resource, Set<String> freeSections) {
        this.file = file;
        this.resource = resource;
        this.freeSections = freeSections;
    }

    public Path file() {
        return file;
    }

    public synchronized void load() throws IOException {
        Files.createDirectories(file.getParent());
        boolean copied = false;
        if (!Files.exists(file)) {
            try (InputStream in = open(resource)) {
                if (in != null) {
                    Files.copy(in, file);
                    copied = true;
                }
            }
        }
        Map<String, Object> loaded = Files.exists(file) ? read(file) : new LinkedHashMap<>();
        Map<String, Object> defaults = readResource();
        boolean changed = merge(loaded, defaults, "");
        data = loaded;
        if (changed && !copied) save();
    }

    private static InputStream open(String resource) {
        InputStream in = YamlConfig.class.getResourceAsStream(Lang.res(resource));
        return in != null ? in : YamlConfig.class.getResourceAsStream(RES + resource);
    }

    private Map<String, Object> readResource() throws IOException {
        try (InputStream in = open(resource)) {
            if (in == null) return new LinkedHashMap<>();
            Object o = loader().load(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            return toStringMap(o);
        }
    }

    private static Map<String, Object> read(Path path) throws IOException {
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            return toStringMap(loader().load(reader));
        }
    }

    private static Yaml loader() {
        return new Yaml(new SafeConstructor(new LoaderOptions()));
    }

    private static Yaml dumper() {
        DumperOptions o = new DumperOptions();
        o.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        o.setIndent(2);
        o.setAllowUnicode(true);
        o.setPrettyFlow(true);
        o.setSplitLines(false);
        o.setWidth(4096);
        return new Yaml(o);
    }

    @SuppressWarnings("unchecked")
    private boolean merge(Map<String, Object> target, Map<String, Object> defaults, String prefix) {
        boolean changed = false;
        for (Map.Entry<String, Object> e : defaults.entrySet()) {
            String path = prefix.isEmpty() ? e.getKey() : prefix + "." + e.getKey();
            if (!target.containsKey(e.getKey())) {
                target.put(e.getKey(), deepCopy(e.getValue()));
                changed = true;
            } else if (!freeSections.contains(path)
                    && target.get(e.getKey()) instanceof Map<?, ?> cur
                    && e.getValue() instanceof Map<?, ?> def) {
                changed |= merge((Map<String, Object>) cur, (Map<String, Object>) def, path);
            }
        }
        return changed;
    }

    public synchronized void save() throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
            w.write(HEADER);
            dumper().dump(data, w);
        }
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public synchronized Map<String, Object> snapshot() {
        return toStringMap(deepCopy(data));
    }

    public synchronized void replace(Map<String, Object> newData) {
        this.data = toStringMap(deepCopy(newData));
    }

    // ------------------------------------------------------------------ odczyt

    public synchronized Object get(String path) {
        Object cur = data;
        for (String part : path.split("\\.")) {
            if (!(cur instanceof Map<?, ?> m)) return null;
            cur = m.get(part);
        }
        return cur;
    }

    public String getString(String path, String def) {
        Object o = get(path);
        return o == null ? def : String.valueOf(o);
    }

    public int getInt(String path, int def) {
        Object o = get(path);
        if (o instanceof Number n) return n.intValue();
        if (o != null) {
            try {
                return Integer.parseInt(String.valueOf(o).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return def;
    }

    public long getLong(String path, long def) {
        Object o = get(path);
        if (o instanceof Number n) return n.longValue();
        if (o != null) {
            try {
                return Long.parseLong(String.valueOf(o).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return def;
    }

    public boolean getBoolean(String path, boolean def) {
        Object o = get(path);
        if (o instanceof Boolean b) return b;
        if (o != null) return Boolean.parseBoolean(String.valueOf(o));
        return def;
    }

    public List<String> getStringList(String path) {
        Object o = get(path);
        List<String> out = new ArrayList<>();
        if (o instanceof List<?> list) {
            for (Object x : list) if (x != null) out.add(String.valueOf(x));
        } else if (o != null && !String.valueOf(o).isBlank()) {
            out.add(String.valueOf(o));
        }
        return out;
    }

    public Map<String, Object> getSection(String path) {
        Object o = get(path);
        return o instanceof Map<?, ?> ? toStringMap(o) : new LinkedHashMap<>();
    }

    public List<Map<String, Object>> getMapList(String path) {
        Object o = get(path);
        List<Map<String, Object>> out = new ArrayList<>();
        if (o instanceof List<?> list) {
            for (Object x : list) if (x instanceof Map<?, ?>) out.add(toStringMap(x));
        }
        return out;
    }

    // ------------------------------------------------------------------ zapis

    @SuppressWarnings("unchecked")
    public synchronized void set(String path, Object value) {
        String[] parts = path.split("\\.");
        Map<String, Object> cur = data;
        for (int i = 0; i < parts.length - 1; i++) {
            Object next = cur.get(parts[i]);
            if (!(next instanceof Map<?, ?>)) {
                next = new LinkedHashMap<String, Object>();
                cur.put(parts[i], next);
            }
            cur = (Map<String, Object>) next;
        }
        if (value == null) cur.remove(parts[parts.length - 1]);
        else cur.put(parts[parts.length - 1], value);
    }

    // ------------------------------------------------------------------ narzędzia

    public static Map<String, Object> toStringMap(Object o) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (o instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                out.put(String.valueOf(e.getKey()), normalize(e.getValue()));
            }
        }
        return out;
    }

    private static Object normalize(Object o) {
        if (o instanceof Map<?, ?>) return toStringMap(o);
        if (o instanceof List<?> l) {
            List<Object> out = new ArrayList<>(l.size());
            for (Object x : l) out.add(normalize(x));
            return out;
        }
        return o;
    }

    private static Object deepCopy(Object o) {
        if (o instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) out.put(String.valueOf(e.getKey()), deepCopy(e.getValue()));
            return out;
        }
        if (o instanceof List<?> l) {
            List<Object> out = new ArrayList<>(l.size());
            for (Object x : l) out.add(deepCopy(x));
            return out;
        }
        return o;
    }

    public static List<String> emptyIfNull(List<String> l) {
        return l == null ? Collections.emptyList() : l;
    }
}
