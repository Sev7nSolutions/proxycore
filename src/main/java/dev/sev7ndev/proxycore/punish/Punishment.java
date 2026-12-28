package dev.sev7ndev.proxycore.punish;

public final class Punishment {

    public enum Type { BAN, MUTE, KICK }

    public int id;
    public Type type;
    public String target;
    public String ip;
    public String reason;
    public String operator;
    public long created;
    public long expires;
    public boolean revoked;
    public String revokedBy;
    public long revokedAt;

    public boolean isActive() {
        if (type == Type.KICK || revoked) return false;
        return expires == 0 || expires > System.currentTimeMillis();
    }

    public boolean isPermanent() {
        return expires == 0;
    }
}
