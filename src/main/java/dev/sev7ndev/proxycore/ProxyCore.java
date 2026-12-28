package dev.sev7ndev.proxycore;

import dev.sev7ndev.proxycore.util.Lang;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import dev.sev7ndev.proxycore.antibot.AntiBot;
import dev.sev7ndev.proxycore.auth.AccountStore;
import dev.sev7ndev.proxycore.auth.AuthCommands;
import dev.sev7ndev.proxycore.auth.AuthManager;
import dev.sev7ndev.proxycore.auth.PremiumResolver;
import dev.sev7ndev.proxycore.command.AdminCommand;
import dev.sev7ndev.proxycore.config.YamlConfig;
import dev.sev7ndev.proxycore.guard.AccessGuard;
import dev.sev7ndev.proxycore.guard.VersionGuard;
import dev.sev7ndev.proxycore.limbo.EmbeddedLimbo;
import dev.sev7ndev.proxycore.message.Messages;
import dev.sev7ndev.proxycore.motd.MotdService;
import dev.sev7ndev.proxycore.panel.WebPanel;
import dev.sev7ndev.proxycore.punish.PunishCommands;
import dev.sev7ndev.proxycore.punish.PunishManager;
import dev.sev7ndev.proxycore.queue.QueueCommands;
import dev.sev7ndev.proxycore.queue.QueueManager;
import dev.sev7ndev.proxycore.server.ServerRegistry;
import dev.sev7ndev.proxycore.texts.WelcomeTexts;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@Plugin(
        id = "minevelocity",
        name = "MineVelocity",
        version = "1.0.0",
        description = "Premium/non-premium login, MOTD, version block, queues, whitelist, antibot and a web panel.",
        url = "https://github.com/sev7ndev",
        authors = {"sev7ndev"}
)
public final class ProxyCore {

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDir;
    private final ExecutorService worker;
    private final long startedAt = System.currentTimeMillis();

    private YamlConfig config;
    private YamlConfig authConfig;
    private YamlConfig motdConfig;
    private YamlConfig protocolConfig;
    private YamlConfig queueConfig;
    private YamlConfig whitelistConfig;
    private YamlConfig messagesConfig;
    private YamlConfig limboConfig;
    private YamlConfig antibotConfig;
    private YamlConfig punishConfig;

    private Messages messages;
    private EmbeddedLimbo limbo;
    private AntiBot antiBot;
    private PunishManager punish;
    private dev.sev7ndev.proxycore.profile.PlayerTracker tracker;
    private dev.sev7ndev.proxycore.guard.MaintenanceScheduler maintenance;
    private AccountStore accounts;
    private PremiumResolver resolver;
    private ServerRegistry servers;
    private AuthManager authManager;
    private QueueManager queueManager;
    private VersionGuard versionGuard;
    private AccessGuard accessGuard;
    private MotdService motdService;
    private WelcomeTexts welcomeTexts;
    private WebPanel panel;

    @Inject
    public ProxyCore(ProxyServer proxy, Logger logger, @DataDirectory Path dataDir) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDir = dataDir;
        AtomicInteger counter = new AtomicInteger();
        this.worker = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "MineVelocity-Worker-" + counter.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    @Subscribe
    public void onInitialize(ProxyInitializeEvent event) {
        try {
            // older versions were called ProxyCore and kept their data in plugins/proxycore
            Path legacy = dataDir.getParent() == null ? null : dataDir.getParent().resolve("proxycore");
            if (legacy != null && !legacy.equals(dataDir) && Files.isDirectory(legacy) && !Files.exists(dataDir)) {
                Files.move(legacy, dataDir);
                logger.info(Lang.t("Przeniesiono dane z plugins/proxycore do {}.", "Moved data from plugins/proxycore to {}."), dataDir);
            }
            Files.createDirectories(dataDir);
            config =new YamlConfig(dataDir.resolve("config.yml"), "config.yml", Set.of("servers"));
            authConfig = new YamlConfig(dataDir.resolve("auth.yml"), "auth.yml", Set.of());
            motdConfig = new YamlConfig(dataDir.resolve("motd.yml"), "motd.yml", Set.of());
            protocolConfig = new YamlConfig(dataDir.resolve("protocol.yml"), "protocol.yml", Set.of());
            queueConfig = new YamlConfig(dataDir.resolve("queue.yml"), "queue.yml", Set.of("categories"));
            whitelistConfig = new YamlConfig(dataDir.resolve("whitelist.yml"), "whitelist.yml", Set.of());
            messagesConfig = new YamlConfig(dataDir.resolve("messages.yml"), "messages.yml", Set.of());
            limboConfig = new YamlConfig(dataDir.resolve("limbo.yml"), "limbo.yml", Set.of());
            antibotConfig = new YamlConfig(dataDir.resolve("antibot.yml"), "antibot.yml", Set.of());
            punishConfig = new YamlConfig(dataDir.resolve("punish.yml"), "punish.yml", Set.of());
            loadConfigs();
        } catch (IOException e) {
            logger.error(Lang.t("Nie udało się wczytać konfiguracji MineVelocity — plugin wyłączony.", "Could not load the MineVelocity config — plugin disabled."), e);
            return;
        }

        messages = new Messages(this);
        accounts = new AccountStore(dataDir.resolve("data").resolve("accounts.json"), logger);
        accounts.load();
        resolver = new PremiumResolver(this);
        servers = new ServerRegistry(this);
        servers.sync();
        limbo = new EmbeddedLimbo(this);
        limbo.apply();
        antiBot = new AntiBot(this);
        punish = new PunishManager(this);
        punish.load();
        tracker = new dev.sev7ndev.proxycore.profile.PlayerTracker(this);
        maintenance = new dev.sev7ndev.proxycore.guard.MaintenanceScheduler(this);
        welcomeTexts = new WelcomeTexts(this);
        welcomeTexts.ensureDefaults();
        versionGuard = new VersionGuard(this);
        accessGuard = new AccessGuard(this);
        motdService = new MotdService(this);
        queueManager = new QueueManager(this);
        authManager = new AuthManager(this);

        var events = proxy.getEventManager();
        events.register(this, antiBot);
        events.register(this, punish);
        events.register(this, tracker);
        events.register(this, versionGuard);
        events.register(this, accessGuard);
        events.register(this, motdService);
        events.register(this, authManager);
        events.register(this, queueManager);

        AuthCommands.register(this);
        QueueCommands.register(this);
        AdminCommand.register(this);
        PunishCommands.register(this);
        var cm = proxy.getCommandManager();
        cm.register(cm.metaBuilder("captcha").aliases("kod").plugin(this).build(), (SimpleCommand) inv -> {
            if (!(inv.source() instanceof Player p)) return;
            if (inv.arguments().length < 1) {
                messages.send(p, "antibot.captcha-usage");
                return;
            }
            antiBot.submitCaptcha(p, inv.arguments()[0]);
        });

        antiBot.start();
        maintenance.start();
        versionGuard.reload();
        accessGuard.reload();
        motdService.reload();
        queueManager.start();

        panel = new WebPanel(this);
        panel.start();

        logger.info(Lang.t("MineVelocity 1.0.0 by sev7ndev — włączony.", "MineVelocity 1.0.0 by sev7ndev — enabled."));
    }

    @Subscribe
    public void onShutdown(ProxyShutdownEvent event) {
        if (panel != null) panel.stop();
        if (queueManager != null) queueManager.stop();
        if (authManager != null) authManager.shutdown();
        if (antiBot != null) antiBot.stop();
        if (maintenance != null) maintenance.stop();
        if (punish != null) punish.close();
        if (limbo != null) limbo.stop();
        if (accounts != null) accounts.close();
        worker.shutdown();
        try {
            worker.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private void loadConfigs() throws IOException {
        config.load();
        authConfig.load();
        motdConfig.load();
        protocolConfig.load();
        queueConfig.load();
        whitelistConfig.load();
        messagesConfig.load();
        limboConfig.load();
        antibotConfig.load();
        punishConfig.load();
    }

    public synchronized String reload() {
        try {
            loadConfigs();
        } catch (Exception e) {
            logger.error(Lang.t("Błąd podczas przeładowania konfiguracji", "Error while reloading the config"), e);
            return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }
        servers.sync();
        limbo.apply();
        antiBot.reload();
        versionGuard.reload();
        accessGuard.reload();
        motdService.reload();
        queueManager.reload();
        resolver.clearCache();
        return null;
    }

    public ProxyServer proxy() { return proxy; }
    public Logger logger() { return logger; }
    public Path dataDir() { return dataDir; }
    public ExecutorService worker() { return worker; }
    public long startedAt() { return startedAt; }

    public YamlConfig config() { return config; }
    public YamlConfig authConfig() { return authConfig; }
    public YamlConfig motdConfig() { return motdConfig; }
    public YamlConfig protocolConfig() { return protocolConfig; }
    public YamlConfig queueConfig() { return queueConfig; }
    public YamlConfig whitelistConfig() { return whitelistConfig; }
    public YamlConfig messagesConfig() { return messagesConfig; }
    public YamlConfig limboConfig() { return limboConfig; }
    public YamlConfig antibotConfig() { return antibotConfig; }
    public YamlConfig punishConfig() { return punishConfig; }
    public EmbeddedLimbo limbo() { return limbo; }
    public AntiBot antiBot() { return antiBot; }
    public PunishManager punish() { return punish; }
    public dev.sev7ndev.proxycore.profile.PlayerTracker tracker() { return tracker; }
    public dev.sev7ndev.proxycore.guard.MaintenanceScheduler maintenance() { return maintenance; }

    public Messages messages() { return messages; }
    public AccountStore accounts() { return accounts; }
    public PremiumResolver resolver() { return resolver; }
    public ServerRegistry servers() { return servers; }
    public AuthManager auth() { return authManager; }
    public QueueManager queue() { return queueManager; }
    public VersionGuard versionGuard() { return versionGuard; }
    public AccessGuard accessGuard() { return accessGuard; }
    public MotdService motd() { return motdService; }
    public WelcomeTexts welcomeTexts() { return welcomeTexts; }
    public WebPanel panel() { return panel; }
}
