package dev.sev7ndev.proxycore.punish;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import dev.sev7ndev.proxycore.ProxyCore;
import dev.sev7ndev.proxycore.util.Durations;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

public final class PunishCommands {

    private interface Action {
        void run(CommandSource src, String[] args);
    }

    private PunishCommands() {
    }

    public static void register(ProxyCore plugin) {
        PunishManager pm = plugin.punish();

        reg(plugin, "ban", new String[0], "proxycore.punish.ban", "punish.usage-ban", 1, (src, a) -> {
            Parsed p = parse(a, false);
            pm.ban(a[0], p.duration, p.reason, PunishManager.operatorName(src));
            plugin.messages().send(src, "punish.done-ban", "player", a[0], "time", timeText(plugin, p.duration));
        });

        reg(plugin, "tempban", new String[]{"tban"}, "proxycore.punish.tempban", "punish.usage-tempban", 2, (src, a) -> {
            Parsed p = parse(a, true);
            if (p.duration <= 0) {
                plugin.messages().send(src, "punish.bad-time", "time", a[1]);
                return;
            }
            pm.ban(a[0], p.duration, p.reason, PunishManager.operatorName(src));
            plugin.messages().send(src, "punish.done-ban", "player", a[0], "time", timeText(plugin, p.duration));
        });

        reg(plugin, "ipban", new String[]{"banip"}, "proxycore.punish.ipban", "punish.usage-ipban", 1, (src, a) -> {
            String ip = pm.resolveIp(a[0]);
            if (ip == null) {
                plugin.messages().send(src, "punish.no-ip", "player", a[0]);
                return;
            }
            Parsed p = parse(a, false);
            String name = ip.equals(a[0]) ? null : a[0];
            pm.banIp(ip, name, p.duration, p.reason, PunishManager.operatorName(src));
            plugin.messages().send(src, "punish.done-ipban", "ip", ip, "time", timeText(plugin, p.duration));
        });

        reg(plugin, "mute", new String[0], "proxycore.punish.mute", "punish.usage-mute", 1, (src, a) -> {
            Parsed p = parse(a, false);
            pm.mute(a[0], p.duration, p.reason, PunishManager.operatorName(src));
            plugin.messages().send(src, "punish.done-mute", "player", a[0], "time", timeText(plugin, p.duration));
        });

        reg(plugin, "tempmute", new String[]{"tmute"}, "proxycore.punish.mute", "punish.usage-tempmute", 2, (src, a) -> {
            Parsed p = parse(a, true);
            if (p.duration <= 0) {
                plugin.messages().send(src, "punish.bad-time", "time", a[1]);
                return;
            }
            pm.mute(a[0], p.duration, p.reason, PunishManager.operatorName(src));
            plugin.messages().send(src, "punish.done-mute", "player", a[0], "time", timeText(plugin, p.duration));
        });

        reg(plugin, "kick", new String[0], "proxycore.punish.kick", "punish.usage-kick", 1, (src, a) -> {
            Optional<Player> target = plugin.proxy().getPlayer(a[0]);
            if (target.isEmpty()) {
                plugin.messages().send(src, "punish.offline", "player", a[0]);
                return;
            }
            String reason = a.length > 1 ? String.join(" ", Arrays.copyOfRange(a, 1, a.length)) : "";
            pm.kick(target.get(), reason, PunishManager.operatorName(src));
        });

        reg(plugin, "unban", new String[]{"pardon"}, "proxycore.punish.unban", "punish.usage-unban", 1, (src, a) -> {
            int n = pm.unban(a[0], PunishManager.operatorName(src));
            plugin.messages().send(src, n > 0 ? "punish.done-unban" : "punish.not-banned", "player", a[0]);
        });

        reg(plugin, "unmute", new String[0], "proxycore.punish.unmute", "punish.usage-unmute", 1, (src, a) -> {
            int n = pm.unmute(a[0], PunishManager.operatorName(src));
            plugin.messages().send(src, n > 0 ? "punish.done-unmute" : "punish.not-muted", "player", a[0]);
        });

        reg(plugin, "kary", new String[]{"history", "historia"}, "proxycore.punish.history", "punish.usage-history", 1, (src, a) -> {
            List<Punishment> list = pm.history(a[0]);
            if (list.isEmpty()) {
                plugin.messages().send(src, "punish.history-empty", "player", a[0]);
                return;
            }
            plugin.messages().send(src, "punish.history-header", "player", a[0], "count", list.size());
            SimpleDateFormat f = new SimpleDateFormat("dd.MM.yyyy HH:mm");
            for (Punishment p : list.subList(0, Math.min(10, list.size()))) {
                String state = p.type == Punishment.Type.KICK ? "—"
                        : p.revoked ? plugin.messages().raw("punish.state-revoked")
                        : p.isActive() ? plugin.messages().raw("punish.state-active")
                        : plugin.messages().raw("punish.state-expired");
                plugin.messages().send(src, "punish.history-line", "id", p.id, "type", p.type.name(),
                        "date", f.format(new Date(p.created)), "reason", p.reason, "operator", p.operator, "state", state);
            }
        });
    }

    private record Parsed(long duration, String reason) {
    }

    private static Parsed parse(String[] a, boolean timeRequired) {
        long duration = 0;
        int reasonFrom = 1;
        if (a.length > 1) {
            long d = Durations.parse(a[1]);
            if (d >= 0) {
                duration = d;
                reasonFrom = 2;
            } else if (timeRequired) {
                return new Parsed(-1, "");
            }
        }
        String reason = a.length > reasonFrom ? String.join(" ", Arrays.copyOfRange(a, reasonFrom, a.length)) : "";
        return new Parsed(duration, reason);
    }

    private static String timeText(ProxyCore plugin, long duration) {
        return duration <= 0 ? plugin.messages().raw("punish.permanent") : Durations.format(duration);
    }

    private static void reg(ProxyCore plugin, String name, String[] aliases, String permission, String usageKey,
                            int minArgs, Action action) {
        CommandManager cm = plugin.proxy().getCommandManager();
        cm.register(cm.metaBuilder(name).aliases(aliases).plugin(plugin).build(), new SimpleCommand() {
            @Override
            public void execute(Invocation inv) {
                if (inv.arguments().length < minArgs) {
                    plugin.messages().send(inv.source(), usageKey);
                    return;
                }
                action.run(inv.source(), inv.arguments());
            }

            @Override
            public boolean hasPermission(Invocation inv) {
                return inv.source().hasPermission(permission);
            }

            @Override
            public List<String> suggest(Invocation inv) {
                String[] a = inv.arguments();
                List<String> out = new ArrayList<>();
                if (a.length <= 1) {
                    String pre = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
                    for (Player p : plugin.proxy().getAllPlayers()) {
                        if (p.getUsername().toLowerCase(Locale.ROOT).startsWith(pre)) out.add(p.getUsername());
                    }
                } else if (a.length == 2 && !name.equals("kick") && !name.startsWith("un") && !name.equals("kary")) {
                    out.addAll(List.of("30m", "1h", "1d", "7d", "30d"));
                }
                return out;
            }
        });
    }
}
