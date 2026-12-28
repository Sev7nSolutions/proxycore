package dev.sev7ndev.proxycore.queue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class QueueCategory {

    public record Node(String server, int maxPlayers) {
    }

    public final String id;
    public final String displayName;
    public final String strategy;
    public final String permission;
    public final String fallback;
    public final boolean enabled;
    public final List<String> aliases;
    public final List<Node> nodes;

    private QueueCategory(String id, String displayName, String strategy, String permission, String fallback,
                          boolean enabled, List<String> aliases, List<Node> nodes) {
        this.id = id;
        this.displayName = displayName;
        this.strategy = strategy;
        this.permission = permission;
        this.fallback = fallback;
        this.enabled = enabled;
        this.aliases = aliases;
        this.nodes = nodes;
    }

    public boolean hasNode(String server) {
        for (Node n : nodes) if (n.server.equalsIgnoreCase(server)) return true;
        return false;
    }

    static QueueCategory from(String id, Map<String, Object> m) {
        String display = str(m.get("display-name"), id.toUpperCase(Locale.ROOT));
        String strategy = str(m.get("strategy"), "LEAST_PLAYERS").toUpperCase(Locale.ROOT);
        String permission = str(m.get("permission"), "");
        String fallback = str(m.get("fallback"), "");
        boolean enabled = !(m.get("enabled") instanceof Boolean b) || b;
        List<String> aliases = new ArrayList<>();
        if (m.get("aliases") instanceof List<?> l) {
            for (Object o : l) if (o != null && !String.valueOf(o).isBlank()) aliases.add(String.valueOf(o).toLowerCase(Locale.ROOT));
        }
        List<Node> nodes = new ArrayList<>();
        Object rawNodes = m.get("nodes");
        if (rawNodes instanceof Map<?, ?> nm) {
            for (Map.Entry<?, ?> e : nm.entrySet()) {
                int max = 0;
                if (e.getValue() instanceof Map<?, ?> nodeCfg && nodeCfg.get("max-players") instanceof Number n) {
                    max = n.intValue();
                } else if (e.getValue() instanceof Number n) {
                    max = n.intValue();
                }
                nodes.add(new Node(String.valueOf(e.getKey()), max));
            }
        } else if (rawNodes instanceof List<?> nl) {
            for (Object o : nl) if (o != null) nodes.add(new Node(String.valueOf(o), 0));
        }
        return new QueueCategory(id.toLowerCase(Locale.ROOT), display, strategy, permission, fallback, enabled, aliases, nodes);
    }

    private static String str(Object o, String def) {
        return o == null ? def : String.valueOf(o);
    }
}
