package net.openvoxel.engine;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

/**
 * Client settings, persisted as a flat properties file (human-editable,
 * no parser dependency). The game layer calls attach() at boot with the
 * file location and the launch-profile render distance (used only to seed
 * the file the first time); everything after that is user-owned.
 *
 * Render distance is a REQUEST: the server's view distance caps it
 * (see VoxelEngine.setServerViewDistanceCap), so a client can never see
 * further than the server streams.
 */
public final class Settings {
    // GLFW key codes, matching the defaults InputHandler used to hardcode.
    // NOTE: must be declared BEFORE INSTANCE — the constructor copies it,
    // and static initializers run in declaration order.
    public static final Map<String, Integer> DEFAULT_BINDS = new HashMap<>();
    static {
        DEFAULT_BINDS.put("pause", 256);         // ESC
        DEFAULT_BINDS.put("inventory", 69);     // E
        DEFAULT_BINDS.put("inventoryMenu", 73); // I
        DEFAULT_BINDS.put("chat", 84);          // T
        DEFAULT_BINDS.put("debug", 290);        // F3
        DEFAULT_BINDS.put("profiler", 295);     // F6
        DEFAULT_BINDS.put("respawn", 82);       // R
        DEFAULT_BINDS.put("perspective", 294);  // F5
    }

    private static final Settings INSTANCE = new Settings();

    public int renderDistance = 4;      // request; server-capped at runtime
    public int volume = 100;             // 0..100 — live once audio exists
    public String renderer = "opengl";   // "opengl" | "vulkan"
    public boolean vsync = true;         // GL swap interval; Vulkan present mode
    public final Map<String, Integer> binds = new HashMap<>(DEFAULT_BINDS);

    private File file;
    private boolean attached;

    private Settings() {}

    public static Settings get() { return INSTANCE; }

    /** True once the game layer attached a file (standalone engine runs
     *  on defaults and must not override explicit constructor values). */
    public synchronized boolean isAttached() { return attached; }

    /** Loads settings from dir; seeds from the launch profile on first run. */
    public synchronized void attach(File dir, int launchRenderDistance) {
        if (attached) return;
        attached = true;
        this.file = new File(dir, "settings.properties");
        if (file.isFile()) {
            Properties p = new Properties();
            try (FileInputStream in = new FileInputStream(file)) {
                p.load(in);
            } catch (IOException e) {
                System.out.println("[settings] failed to load, using defaults: " + e);
                return;
            }
            renderDistance = clampInt(parseInt(p, "renderDistance", renderDistance), 2, 32);
            volume = clampInt(parseInt(p, "volume", volume), 0, 100);
            String r = p.getProperty("renderer");
            if (r != null && (r.equals("opengl") || r.equals("vulkan"))) renderer = r;
            String v = p.getProperty("vsync");
            if (v != null) vsync = Boolean.parseBoolean(v);
            for (String action : DEFAULT_BINDS.keySet()) {
                int code = parseInt(p, "bind." + action, DEFAULT_BINDS.get(action));
                binds.put(action, code);
            }
        } else {
            // First run: the launcher profile's distance is the starting value.
            renderDistance = clampInt(launchRenderDistance, 2, 32);
            save();
        }
    }

    /** Standalone engine (no game layer): in-memory defaults only. */
    public synchronized void attachDefaults() {
        attached = true;
    }

    public synchronized void save() {
        if (file == null) return;
        Properties p = new Properties();
        p.setProperty("renderDistance", String.valueOf(renderDistance));
        p.setProperty("volume", String.valueOf(volume));
        p.setProperty("renderer", renderer);
        p.setProperty("vsync", String.valueOf(vsync));
        for (Map.Entry<String, Integer> e : binds.entrySet()) {
            p.setProperty("bind." + e.getKey(), String.valueOf(e.getValue()));
        }
        try (FileOutputStream out = new FileOutputStream(file)) {
            p.store(out, "OpenVoxel client settings");
        } catch (IOException e) {
            System.out.println("[settings] failed to save: " + e);
        }
    }

    /** GLFW key code for an action (defaults if never customized). */
    public int bind(String action) {
        Integer c = binds.get(action);
        return c != null ? c : DEFAULT_BINDS.getOrDefault(action, -1);
    }

    private static int parseInt(Properties p, String key, int dflt) {
        try {
            return Integer.parseInt(p.getProperty(key, String.valueOf(dflt)).trim());
        } catch (NumberFormatException e) {
            return dflt;
        }
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
