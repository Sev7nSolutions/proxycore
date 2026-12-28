package dev.sev7ndev.proxycore.util;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Durations {

    private static final Pattern PART = Pattern.compile("(\\d+)(mo|y|w|d|h|m|s)");

    private Durations() {
    }

    public static long parse(String raw) {
        if (raw == null) return -1;
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.equals("perm") || s.equals("permanent") || s.equals("na-zawsze") || s.equals("0")) return 0;
        if (s.isEmpty()) return -1;
        Matcher m = PART.matcher(s);
        long total = 0;
        int end = 0;
        while (m.find()) {
            if (m.start() != end) return -1;
            end = m.end();
            long n = Long.parseLong(m.group(1));
            total += n * switch (m.group(2)) {
                case "s" -> 1_000L;
                case "m" -> 60_000L;
                case "h" -> 3_600_000L;
                case "d" -> 86_400_000L;
                case "w" -> 604_800_000L;
                case "mo" -> 2_592_000_000L;
                case "y" -> 31_536_000_000L;
                default -> 0L;
            };
        }
        return end == s.length() && total > 0 ? total : -1;
    }

    public static String format(long millis) {
        if (millis <= 0) return "0s";
        long s = millis / 1000;
        long d = s / 86_400;
        s %= 86_400;
        long h = s / 3_600;
        s %= 3_600;
        long m = s / 60;
        s %= 60;
        StringBuilder sb = new StringBuilder();
        if (d > 0) sb.append(d).append("d ");
        if (h > 0) sb.append(h).append("h ");
        if (m > 0 && d == 0) sb.append(m).append("m ");
        if (s > 0 && d == 0 && h == 0) sb.append(s).append("s ");
        return sb.toString().trim();
    }
}
