package net.openvoxel.engine;

import java.io.InputStream;
import java.util.Properties;

/**
 * The game version of this build, straight from the Maven version via the
 * filtered build.properties resource. Single source of truth: the version
 * string IS the protocol version — HELLO carries it and the server requires
 * an exact match, so a client and server built from the same tree can never
 * disagree silently. Never hand-maintain a protocol counter again.
 */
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

    /**
     * Compares the numeric CORE of two version strings ("0.0.8-Debug" ->
     * 0.0.8). Returns -1 if a's core is older, 1 if newer, 0 if the cores
     * are equal (qualifiers like -Debug/-Alpha are NOT orderable — callers
     * should treat a core-equal mismatch as "different build", not "older").
     * Tolerates missing parts and garbage input (treated as 0.0.0).
     */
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
