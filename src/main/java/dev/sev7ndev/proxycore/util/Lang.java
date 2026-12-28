package dev.sev7ndev.proxycore.util;

import java.io.InputStream;
import java.util.Properties;

public final class Lang {

    private static final String CODE = load();

    private Lang() {}

    private static String load() {
        try (InputStream in = Lang.class.getResourceAsStream("/proxycore/edition.properties")) {
            if (in != null) {
                Properties p = new Properties();
                p.load(in);
                String v = p.getProperty("lang", "en").trim().toLowerCase();
                if (v.equals("pl") || v.equals("en")) return v;
            }
        } catch (Exception ignored) {
        }
        return "en";
    }

    public static String code() {
        return CODE;
    }

    public static boolean pl() {
        return CODE.equals("pl");
    }

    public static String t(String pl, String en) {
        return pl() ? pl : en;
    }

    public static String res(String name) {
        return "/proxycore/lang/" + CODE + "/" + name;
    }
}
