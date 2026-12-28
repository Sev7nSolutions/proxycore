package dev.sev7ndev.proxycore.auth;

import dev.sev7ndev.proxycore.util.Lang;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class AccountStore {

    private static final Type LIST_TYPE = new TypeToken<List<Account>>() {}.getType();

    private final Path file;
    private final Logger logger;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final ConcurrentHashMap<String, Account> accounts = new ConcurrentHashMap<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "MineVelocity-Storage");
        t.setDaemon(true);
        return t;
    });

    public AccountStore(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    public void load() {
        accounts.clear();
        if (!Files.exists(file)) return;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            List<Account> list = gson.fromJson(r, LIST_TYPE);
            if (list != null) {
                for (Account a : list) {
                    if (a != null && a.name != null) accounts.put(key(a.name), a);
                }
            }
            logger.info(Lang.t("Wczytano {} kont graczy.", "Loaded {} player accounts."), accounts.size());
        } catch (Exception e) {
            logger.error(Lang.t("Nie udało się wczytać {}", "Could not load {}"), file, e);
        }
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    public Account get(String name) {
        return accounts.get(key(name));
    }

    public Collection<Account> all() {
        return accounts.values();
    }

    public int size() {
        return accounts.size();
    }

    public void put(Account account) {
        accounts.put(key(account.name), account);
        save();
    }

    public Account remove(String name) {
        Account a = accounts.remove(key(name));
        if (a != null) save();
        return a;
    }

    public int countByRegisterIp(String ip) {
        int c = 0;
        for (Account a : accounts.values()) if (ip.equals(a.registerIp) && a.hasPassword()) c++;
        return c;
    }

    public void save() {
        if (!io.isShutdown()) io.execute(this::writeNow);
    }

    private synchronized void writeNow() {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                gson.toJson(new ArrayList<>(accounts.values()), LIST_TYPE, w);
            }
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            logger.error(Lang.t("Nie udało się zapisać kont graczy", "Could not save player accounts"), e);
        }
    }

    public void close() {
        io.shutdown();
        try {
            io.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        writeNow();
    }
}
