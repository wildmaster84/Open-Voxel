package net.openvoxel.engine;

import java.io.InputStream;
import java.util.Properties;

public final class EngineVersion {
    private static final String VERSION = load();

    private static String load() {
        try (InputStream in = EngineVersion.class
                .getResourceAsStream("build.properties")) {
            if (in == null) return "unknown";
            Properties p = new Properties();
            p.load(in);
            String v = p.getProperty("game.version", "unknown").trim();
            return v.isEmpty() ? "unknown" : v;
        } catch (Exception e) {
            return "unknown";
        }
    }

    public static String get() { return VERSION; }

    public static int compareCore(String a, String b) {
        int[] ca = parseCore(a);
        int[] cb = parseCore(b);
        for (int i = 0; i < 3; i++) {
            if (ca[i] != cb[i]) return ca[i] < cb[i] ? -1 : 1;
        }
        return 0;
    }

    private static int[] parseCore(String v) {
        int[] out = {0, 0, 0};
        if (v == null) return out;
        int dash = v.indexOf('-');
        String core = (dash >= 0) ? v.substring(0, dash) : v;
        String[] parts = core.split("\\.");
        for (int i = 0; i < 3 && i < parts.length; i++) {
            try {
                out[i] = Integer.parseInt(parts[i].trim());
            } catch (NumberFormatException ignored) {
                break;
            }
        }
        return out;
    }

    private EngineVersion() {}
}
