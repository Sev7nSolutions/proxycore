package dev.sev7ndev.proxycore.util;

import com.velocitypowered.api.network.ProtocolVersion;

import java.util.ArrayList;
import java.util.List;

public final class Versions {

    private Versions() {
    }

    public static List<ProtocolVersion> known() {
        List<ProtocolVersion> out = new ArrayList<>();
        for (ProtocolVersion v : ProtocolVersion.values()) {
            if (v.isUnknown() || v.isLegacy()) continue;
            out.add(v);
        }
        return out;
    }

    public static ProtocolVersion parse(String s, ProtocolVersion def) {
        if (s == null || s.isBlank()) return def;
        String v = s.trim().toLowerCase();
        if (v.equals("latest") || v.equals("max") || v.equals("najnowsza")) return ProtocolVersion.MAXIMUM_VERSION;
        if (v.equals("oldest") || v.equals("min") || v.equals("najstarsza")) return ProtocolVersion.MINIMUM_VERSION;
        for (ProtocolVersion pv : known()) {
            if (pv.getVersionsSupportedBy().contains(v)) return pv;
        }
        try {
            ProtocolVersion pv = ProtocolVersion.getProtocolVersion(Integer.parseInt(v));
            if (!pv.isUnknown()) return pv;
        } catch (NumberFormatException ignored) {
        }
        return def;
    }

    public static String name(ProtocolVersion v) {
        return v.getMostRecentSupportedVersion();
    }

    public static String lowName(ProtocolVersion v) {
        return v.getVersionIntroducedIn();
    }
}
