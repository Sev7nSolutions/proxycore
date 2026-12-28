package dev.sev7ndev.proxycore.auth;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import dev.sev7ndev.proxycore.ProxyCore;

import java.util.List;
import java.util.function.BiConsumer;

public final class AuthCommands {

    private AuthCommands() {
    }

    public static void register(ProxyCore plugin) {
        AuthManager auth = plugin.auth();

        reg(plugin, "register", new String[]{"reg", "zarejestruj"}, (p, a) -> {
            if (a.length < 2) {
                plugin.messages().send(p, "auth.usage-register");
                return;
            }
            auth.register(p, a[0], a[1]);
        });

        reg(plugin, "login", new String[]{"l", "zaloguj"}, (p, a) -> {
            if (a.length < 1) {
                plugin.messages().send(p, "auth.usage-login");
                return;
            }
            auth.login(p, a[0]);
        });

        reg(plugin, "changepassword", new String[]{"zmienhaslo", "changepass"}, (p, a) -> {
            if (a.length < 2) {
                plugin.messages().send(p, "auth.usage-changepassword");
                return;
            }
            auth.changePassword(p, a[0], a[1]);
        });

        reg(plugin, "premium", new String[0], (p, a) -> {
            if (a.length < 1 || !(a[0].equalsIgnoreCase("potwierdz") || a[0].equalsIgnoreCase("confirm"))) {
                plugin.messages().send(p, "auth.premium-confirm");
                return;
            }
            auth.enablePremium(p);
        });

        reg(plugin, "cracked", new String[]{"nonpremium"}, (p, a) -> {
            if (a.length < 2) {
                plugin.messages().send(p, "auth.cracked-usage");
                return;
            }
            auth.disablePremium(p, a[0], a[1]);
        });
    }

    private static void reg(ProxyCore plugin, String name, String[] aliases, BiConsumer<Player, String[]> action) {
        CommandManager cm = plugin.proxy().getCommandManager();
        CommandMeta meta = cm.metaBuilder(name).aliases(aliases).plugin(plugin).build();
        cm.register(meta, new SimpleCommand() {
            @Override
            public void execute(Invocation invocation) {
                if (!(invocation.source() instanceof Player p)) {
                    plugin.messages().send(invocation.source(), "general.only-players");
                    return;
                }
                action.accept(p, invocation.arguments());
            }

            @Override
            public List<String> suggest(Invocation invocation) {
                return List.of();
            }
        });
    }
}
