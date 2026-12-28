package dev.sev7ndev.proxycore.auth;

public final class Account {
    public String name;
    public String passwordHash;
    public boolean premium;
    public String premiumUuid;
    public String registerIp;
    public String lastIp;
    public long registeredAt;
    public long lastLogin;

    // ---- statystyki do profilu w panelu
    public long playtime;
    public long lastQuit;
    public int joins;
    public String lastServer;
    public String lastVersion;
    public String lastClient;
    public java.util.List<String> ipHistory;

    public Account() {
    }

    public Account(String name) {
        this.name = name;
        this.registeredAt = System.currentTimeMillis();
    }

    public boolean hasPassword() {
        return passwordHash != null && !passwordHash.isEmpty();
    }
}
