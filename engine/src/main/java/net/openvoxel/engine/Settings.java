package net.openvoxel.engine;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

public final class Settings {
    public static final Map<String, Integer> DEFAULT_BINDS = new HashMap<>();
    static {
        DEFAULT_BINDS.put("pause", 256);         // ESC
        DEFAULT_BINDS.put("inventory", 69);     // E
        DEFAULT_BINDS.put("inventoryMenu", 73); // I
        DEFAULT_BINDS.put("crafting", 67);      // C
        DEFAULT_BINDS.put("chat", 84);          // T
        DEFAULT_BINDS.put("debug", 290);        // F3
        DEFAULT_BINDS.put("profiler", 295);     // F6
        DEFAULT_BINDS.put("respawn", 82);       // R
        DEFAULT_BINDS.put("perspective", 294);  // F5
    }

    private static final Settings INSTANCE = new Settings();

    public int renderDistance = 4;      // request; server-capped at runtime
    public int volume = 100;             // 0..100; live once audio exists
    public String renderer = "opengl";   // "opengl" | "vulkan"
    public boolean vsync = true;         // GL swap interval; Vulkan present mode
    public boolean atmosphericFog = true;
    public boolean directionalLighting = true;
    public boolean waterEffects = true;
    // 0 off, 1 low (1024/48), 2 medium (1536/72), 3 high (2048/96)
    public int sunShadows = 1;
    public int antiAliasingSamples = 2;  // OpenGL/Vulkan framebuffer; restart
    public final Map<String, Integer> binds = new HashMap<>(DEFAULT_BINDS);

    private File file;
    private boolean attached;

    private Settings() {}

    public static Settings get() { return INSTANCE; }

    public synchronized boolean isAttached() { return attached; }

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
        renderDistance = clampInt(parseInt(p, "renderDistance", renderDistance), 2, 64);
            volume = clampInt(parseInt(p, "volume", volume), 0, 100);
            String r = p.getProperty("renderer");
            if (r != null && (r.equals("opengl") || r.equals("vulkan"))) renderer = r;
            String v = p.getProperty("vsync");
            if (v != null) vsync = Boolean.parseBoolean(v);
            atmosphericFog = Boolean.parseBoolean(p.getProperty("atmosphericFog", "true"));
            directionalLighting = Boolean.parseBoolean(p.getProperty("directionalLighting", "true"));
            waterEffects = Boolean.parseBoolean(p.getProperty("waterEffects", "true"));
            sunShadows = clampInt(parseInt(p, "sunShadows", sunShadows), 0, 3);
            int samples = parseInt(p, "antiAliasingSamples", antiAliasingSamples);
            antiAliasingSamples = samples == 2 || samples == 4 || samples == 8 ? samples : 0;
            for (String action : DEFAULT_BINDS.keySet()) {
                int code = parseInt(p, "bind." + action, DEFAULT_BINDS.get(action));
                binds.put(action, code);
            }
        } else {
        renderDistance = clampInt(launchRenderDistance, 2, 64);
            save();
        }
    }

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
        p.setProperty("atmosphericFog", String.valueOf(atmosphericFog));
        p.setProperty("directionalLighting", String.valueOf(directionalLighting));
        p.setProperty("waterEffects", String.valueOf(waterEffects));
        p.setProperty("sunShadows", String.valueOf(sunShadows));
        p.setProperty("antiAliasingSamples", String.valueOf(antiAliasingSamples));
        for (Map.Entry<String, Integer> e : binds.entrySet()) {
            p.setProperty("bind." + e.getKey(), String.valueOf(e.getValue()));
        }
        try (FileOutputStream out = new FileOutputStream(file)) {
            p.store(out, "OpenVoxel client settings");
        } catch (IOException e) {
            System.out.println("[settings] failed to save: " + e);
        }
    }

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
