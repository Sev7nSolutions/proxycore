package dev.sev7ndev.proxycore.command;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import dev.sev7ndev.proxycore.ProxyCore;
import dev.sev7ndev.proxycore.auth.Account;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class AdminCommand implements SimpleCommand {

    private static final List<String> SUBS = List.of("reload", "panel", "resetpassword", "whitelist", "maintenance",
            "unregister", "setpremium", "info");

    private final ProxyCore plugin;

    private AdminCommand(ProxyCore plugin) {
        this.plugin = plugin;
    }

    public static void register(ProxyCore plugin) {
        CommandManager cm = plugin.proxy().getCommandManager();
        cm.register(cm.metaBuilder("minevelocity").aliases("mv", "proxycore", "pc").plugin(plugin).build(), new AdminCommand(plugin));
    }

    @Override
    public boolean hasPermission(Invocation inv) {
        return inv.source().hasPermission("proxycore.admin");
    }

    @Override
    public void execute(Invocation inv) {
        CommandSource s = inv.source();
        String[] a = inv.arguments();
        if (a.length == 0) {
            plugin.messages().send(s, "admin.help");
            return;
        }
        try {
            switch (a[0].toLowerCase(Locale.ROOT)) {
                case "reload" -> {
                    String err = plugin.reload();
                    plugin.messages().send(s, err == null ? "admin.reloaded" : "admin.reload-failed", "error", err == null ? "" : err);
                }
                case "panel" -> plugin.messages().send(s, "admin.panel-info", "url", plugin.panel().publicUrl());
                case "resetpassword" -> {
                    if (!(s instanceof ConsoleCommandSource)) {
                        plugin.messages().send(s, "admin.console-only");
                        return;
                    }
                    plugin.panel().resetPassword();
                }
                case "whitelist" -> whitelist(s, a);
                case "maintenance" -> {
                    if (a.length < 2) {
                        plugin.messages().send(s, "admin.usage-maintenance");
                        return;
                    }
                    boolean on = a[1].equalsIgnoreCase("on") || a[1].equalsIgnoreCase("true");
                    plugin.config().set("maintenance.enabled", on);
                    plugin.config().save();
                    plugin.reload();
                    plugin.messages().send(s, on ? "admin.maintenance-on" : "admin.maintenance-off");
                }
                case "unregister" -> {
                    if (a.length < 2) {
                        plugin.messages().send(s, "admin.usage-unregister");
                        return;
                    }
                    boolean ok = plugin.auth().adminUnregister(a[1]);
                    plugin.messages().send(s, ok ? "admin.unregistered" : "admin.no-account", "player", a[1]);
                }
                case "setpremium" -> {
                    if (a.length < 3) {
                        plugin.messages().send(s, "admin.usage-setpremium");
                        return;
                    }
                    boolean premium = Boolean.parseBoolean(a[2]) || a[2].equalsIgnoreCase("tak");
                    plugin.auth().adminSetPremium(a[1], premium);
                    plugin.messages().send(s, "admin.premium-set", "player", a[1], "value", premium ? "premium" : "non-premium");
                }
                case "info" -> {
                    if (a.length < 2) {
                        plugin.messages().send(s, "admin.usage-info");
                        return;
                    }
                    Account acc = plugin.accounts().get(a[1]);
                    if (acc == null) {
                        plugin.messages().send(s, "admin.no-account", "player", a[1]);
                        return;
                    }
                    SimpleDateFormat f = new SimpleDateFormat("dd.MM.yyyy HH:mm");
                    plugin.messages().send(s, "admin.account-info",
                            "player", acc.name,
                            "type", acc.premium ? "premium" : "non-premium",
                            "registered", acc.registeredAt > 0 ? f.format(new Date(acc.registeredAt)) : "—",
                            "last", acc.lastLogin > 0 ? f.format(new Date(acc.lastLogin)) : "—",
                            "ip", acc.lastIp == null ? "—" : acc.lastIp);
                }
                default -> plugin.messages().send(s, "admin.help");
            }
        } catch (IOException e) {
            plugin.messages().send(s, "admin.reload-failed", "error", e.getMessage());
        }
    }

    private void whitelist(CommandSource s, String[] a) throws IOException {
        if (a.length < 2) {
            plugin.messages().send(s, "admin.usage-whitelist");
            return;
        }
        switch (a[1].toLowerCase(Locale.ROOT)) {
            case "on", "off" -> {
                plugin.whitelistConfig().set("enabled", a[1].equalsIgnoreCase("on"));
                plugin.whitelistConfig().save();
                plugin.reload();
                plugin.messages().send(s, a[1].equalsIgnoreCase("on") ? "admin.whitelist-on" : "admin.whitelist-off");
            }
            case "add" -> {
                if (a.length < 3) {
                    plugin.messages().send(s, "admin.usage-whitelist");
                    return;
                }
                boolean ok = plugin.accessGuard().addToWhitelist(a[2]);
                plugin.messages().send(s, ok ? "admin.whitelist-added" : "admin.whitelist-exists", "player", a[2]);
            }
            case "remove" -> {
                if (a.length < 3) {
                    plugin.messages().send(s, "admin.usage-whitelist");
                    return;
                }
                boolean ok = plugin.accessGuard().removeFromWhitelist(a[2]);
                plugin.messages().send(s, ok ? "admin.whitelist-removed" : "admin.whitelist-missing", "player", a[2]);
            }
            case "list" -> plugin.messages().send(s, "admin.whitelist-list",
                    "players", String.join(", ", plugin.whitelistConfig().getStringList("players")));
            default -> plugin.messages().send(s, "admin.usage-whitelist");
        }
    }

    @Override
    public List<String> suggest(Invocation inv) {
        String[] a = inv.arguments();
        List<String> out = new ArrayList<>();
        if (a.length <= 1) {
            String pre = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
            for (String sub : SUBS) if (sub.startsWith(pre)) out.add(sub);
        } else if (a.length == 2 && a[0].equalsIgnoreCase("whitelist")) {
            out.addAll(List.of("on", "off", "add", "remove", "list"));
        } else if (a.length == 2 && a[0].equalsIgnoreCase("maintenance")) {
            out.addAll(List.of("on", "off"));
        } else if (a.length == 3 && a[0].equalsIgnoreCase("setpremium")) {
            out.addAll(List.of("true", "false"));
        }
        return out;
    }
}
