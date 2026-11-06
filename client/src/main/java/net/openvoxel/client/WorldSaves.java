package net.openvoxel.client;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.Random;
import java.util.stream.Stream;

/**
 * Singleplayer world registry. Each world lives at ./saves/&lt;folder&gt;/
 * with a world.dat (chunk data, written by the integrated server) and a
 * world.properties (name/seed/created/lastPlayed, written here).
 *
 * One-time migration: a legacy ./world directory (pre-multiple-worlds
 * singleplayer) is moved to ./saves/My World on first scan.
 */
public final class WorldSaves {
    private static final File SAVES_DIR = new File("./saves");
    private static final File LEGACY_DIR = new File("./world");
    private static final String META = "world.properties";

    private WorldSaves() {}

    public static final class Entry {
        public final File dir;
        public String name;
        public long seed;
        public long created;
        public long lastPlayed;
        /** Protocol.MODE_SURVIVAL (0) or MODE_CREATIVE (1); default creative. */
        public int gameMode = net.openvoxel.engine.net.Protocol.MODE_CREATIVE;

        Entry(File dir) { this.dir = dir; }
    }

    /** All known worlds, most-recently-played first. */
    public static List<Entry> list() {
        migrateLegacy();
        List<Entry> out = new ArrayList<>();
        File[] kids = SAVES_DIR.listFiles(File::isDirectory);
        if (kids != null) {
            for (File dir : kids) {
                File meta = new File(dir, META);
                File dat = new File(dir, "world.dat");
                if (!meta.exists() && !dat.exists()) continue; // not a world folder
                Entry e = new Entry(dir);
                loadMeta(e);
                out.add(e);
            }
        }
        out.sort(Comparator.comparingLong((Entry e) -> e.lastPlayed).reversed());
        return out;
    }

    /** Create a new world folder + metadata. Returns the entry to play. */
    public static Entry create(String name, long seed) {
        return create(name, seed, net.openvoxel.engine.net.Protocol.MODE_CREATIVE);
    }

    /** Create a new world folder + metadata with a game mode. */
    public static Entry create(String name, long seed, int gameMode) {
        if (name == null || name.trim().isEmpty()) name = "New World";
        name = name.trim();
        File dir = uniqueDir(slug(name));
        if (!dir.mkdirs()) throw new UncheckedIOException(new IOException("cannot create " + dir));
        Entry e = new Entry(dir);
        e.name = name;
        e.seed = seed;
        e.gameMode = gameMode;
        e.created = System.currentTimeMillis();
        e.lastPlayed = e.created;
        saveMeta(e);
        return e;
    }

    /** Persist metadata edits from the world-options screen (rename,
     *  game mode). The save folder name never changes — display name is
     *  metadata only, MC-style. */
    public static void save(Entry e) {
        saveMeta(e);
    }

    /** Update the last-played timestamp (called on join). */
    public static void touch(Entry e) {
        e.lastPlayed = System.currentTimeMillis();
        saveMeta(e);
    }

    public static void delete(Entry e) {
        try {
            if (e.dir.exists()) {
                // try-with-resources: Files.walk holds a directory handle,
                // and an unclosed stream can keep the tree undeletable
                // (Windows). Log per-file failures instead of ignoring them.
                try (Stream<Path> stream = Files.walk(e.dir.toPath())) {
                    stream.sorted(Comparator.reverseOrder())
                            .forEach(p -> {
                                if (!p.toFile().delete() && Files.exists(p)) {
                                    System.out.println("[singleplayer] couldn't delete " + p);
                                }
                            });
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** Blank/non-numeric seed text -> random or hashed, MC-style. */
    public static long parseSeed(String text) {
        if (text == null) return new Random().nextLong();
        String t = text.trim();
        if (t.isEmpty()) return new Random().nextLong();
        try {
            return Long.parseLong(t);
        } catch (NumberFormatException nfe) {
            return t.hashCode();
        }
    }

    // ------------------------------------------------------------------

    private static void migrateLegacy() {
        try {
            if (SAVES_DIR.exists()) return;                 // migration already ran (or user has saves)
            File legacyDat = new File(LEGACY_DIR, "world.dat");
            if (!legacyDat.exists()) return;                // nothing to migrate
            File dest = uniqueDir("My World");
            if (!SAVES_DIR.mkdirs()) return;
            Files.move(LEGACY_DIR.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE);
            Entry e = new Entry(dest);
            e.name = "My World";
            e.seed = 2025L;                                 // the old hardcoded singleplayer seed
            e.created = legacyDat.lastModified();
            e.lastPlayed = e.created;
            saveMeta(e);
            System.out.println("[singleplayer] migrated legacy ./world to " + dest);
        } catch (Exception ex) {
            System.out.println("[singleplayer] legacy migration skipped: " + ex.getMessage());
        }
    }

    private static String slug(String name) {
        String s = name.replaceAll("[\\\\/:*?\"<>|]", "").trim();
        return s.isEmpty() ? "world" : s;
    }

    private static File uniqueDir(String base) {
        File dir = new File(SAVES_DIR, base);
        int n = 2;
        while (dir.exists()) dir = new File(SAVES_DIR, base + "-" + (n++));
        return dir;
    }

    private static void loadMeta(Entry e) {
        e.name = e.dir.getName();
        e.seed = 0L;
        e.created = e.dir.lastModified();
        e.lastPlayed = e.created;
        File meta = new File(e.dir, META);
        if (!meta.exists()) return;
        Properties p = new Properties();
        try (FileInputStream in = new FileInputStream(meta)) {
            p.load(in);
            e.name = p.getProperty("name", e.name);
            e.seed = Long.parseLong(p.getProperty("seed", "0").trim());
            e.created = Long.parseLong(p.getProperty("created", "0").trim());
            e.lastPlayed = Long.parseLong(p.getProperty("lastPlayed", "0").trim());
            e.gameMode = "survival".equalsIgnoreCase(p.getProperty("gamemode", "creative").trim())
                    ? net.openvoxel.engine.net.Protocol.MODE_SURVIVAL
                    : net.openvoxel.engine.net.Protocol.MODE_CREATIVE;
        } catch (Exception ex) {
            System.out.println("[singleplayer] bad metadata in " + e.dir + ": " + ex.getMessage());
        }
    }

    private static void saveMeta(Entry e) {
        Properties p = new Properties();
        p.setProperty("name", e.name);
        p.setProperty("seed", Long.toString(e.seed));
        p.setProperty("created", Long.toString(e.created));
        p.setProperty("lastPlayed", Long.toString(e.lastPlayed));
        p.setProperty("gamemode",
                e.gameMode == net.openvoxel.engine.net.Protocol.MODE_SURVIVAL ? "survival" : "creative");
        try (FileOutputStream out = new FileOutputStream(new File(e.dir, META))) {
            p.store(out, "OpenVoxel world");
        } catch (IOException ex) {
            System.out.println("[singleplayer] cannot write metadata: " + ex.getMessage());
        }
    }
}
