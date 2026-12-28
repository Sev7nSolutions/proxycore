package dev.sev7ndev.proxycore.queue;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import dev.sev7ndev.proxycore.ProxyCore;

import java.util.List;

public final class QueueCommands {

    private QueueCommands() {
    }

    public static void register(ProxyCore plugin) {
        CommandManager cm = plugin.proxy().getCommandManager();
        QueueManager q = plugin.queue();

        cm.register(cm.metaBuilder("queue").aliases("kolejka").plugin(plugin).build(), new SimpleCommand() {
            @Override
            public void execute(Invocation inv) {
                if (!(inv.source() instanceof Player p)) {
                    plugin.messages().send(inv.source(), "general.only-players");
                    return;
                }
                String[] a = inv.arguments();
                if (a.length > 0 && (a[0].equalsIgnoreCase("leave") || a[0].equalsIgnoreCase("opusc"))) {
                    q.leave(p);
                    return;
                }
                String cat = q.queueOf(p.getUniqueId());
                if (cat == null) {
                    plugin.messages().send(p, "queue.not-in");
                    return;
                }
                QueueCategory c = q.category(cat);
                plugin.messages().send(p, "queue.status", "category", c == null ? cat : c.displayName,
                        "position", q.position(p.getUniqueId()));
            }

            @Override
            public List<String> suggest(Invocation inv) {
                return List.of("leave");
            }
        });
    }
}
