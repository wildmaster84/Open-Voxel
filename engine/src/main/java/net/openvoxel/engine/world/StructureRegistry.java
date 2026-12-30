package net.openvoxel.engine.world;

import net.openvoxel.engine.world.block.BlockRegistry;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.io.InputStream;
import java.net.URL;
import java.util.Collections;
import java.util.Enumeration;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import net.openvoxel.engine.world.block.Block;

public final class StructureRegistry {

    public static final class Spawn {
        public final StructureDefinition def;
        public final int rotation;
        public final int anchorY; 

        Spawn(StructureDefinition def, int rotation, int anchorY) {
            this.def = def; this.rotation = rotation; this.anchorY = anchorY;
        }

        public void paste(Chunk chunk, int ax, int az) {
            final long air = BlockRegistry.AIR.getId();
            for (StructureDefinition.Block b : def.blocks) {
                int[] r = StructureDefinition.rotOffset(b.dx, b.dz, rotation);
                int lx = ax + r[0], lz = az + r[1];
                int y = anchorY + b.dy;
                if (lx < 0 || lx >= Chunk.SIZE || lz < 0 || lz >= Chunk.SIZE
                        || y < 0 || y >= Chunk.HEIGHT) continue;
                if (!b.replaceAlways && chunk.getState(lx, y, lz) != air) continue;
                chunk.setState(lx, y, lz, def.rotateState(b, rotation));
            }
        }
    }

    private static final class Group {
        final String name;
        final List<StructureDefinition> members = new ArrayList<>();
        Group(String name) { this.name = name; }
        StructureDefinition rules() { return members.get(0); }
    }

    private static volatile StructureRegistry instance;

    public static StructureRegistry get() {
        StructureRegistry r = instance;
        if (r == null) {
            synchronized (StructureRegistry.class) {
                if (instance == null) instance = load();
                r = instance;
            }
        }
        return r;
    }

    public static synchronized void reload() {
        instance = load();
    }

    private static StructureRegistry load() {
        StructureRegistry reg = new StructureRegistry();
        String override = System.getProperty("openvoxel.structures");
        Path dir = Paths.get(override != null ? override : "structures");
        if (Files.isDirectory(dir)) {
            loadFromDir(reg, dir);
        } else {
            if (override != null)
                System.err.println("[structures] -Dopenvoxel.structures=" + override
                        + ": not a directory, falling back to embedded");
            loadEmbedded(reg);
        }
        return reg;
    }

    private static void loadFromDir(StructureRegistry reg, Path dir) {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.json")) {
            for (Path p : ds) files.add(p);
        } catch (IOException e) {
            System.err.println("[structures] failed to list " + dir + ": " + e.getMessage());
            return;
        }
        files.sort(null);
        for (Path p : files) {
            try {
                String text = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
                reg.add(StructureDefinition.load(p.getFileName().toString(), stripBom(text)));
            } catch (RuntimeException | IOException e) {
                System.err.println("[structures] skipping " + p.getFileName() + ": " + e.getMessage());
            }
        }
        report(reg, dir.toString());
    }

    private static void loadEmbedded(StructureRegistry reg) {
        try {
            URL loc = StructureRegistry.class.getProtectionDomain()
                    .getCodeSource().getLocation();
            Path base = Paths.get(loc.toURI());
            List<String[]> entries = new ArrayList<>();
            if (Files.isDirectory(base)) {
                Path dir = base.resolve("structures");
                if (Files.isDirectory(dir)) {
                    List<Path> files = new ArrayList<>();
                    try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.json")) {
                        for (Path p : ds) files.add(p);
                    }
                    files.sort(null);
                    for (Path p : files)
                        entries.add(new String[]{ p.getFileName().toString(), new String(Files.readAllBytes(p), StandardCharsets.UTF_8) });
                }
            } else {
                try (JarFile jar = new JarFile(base.toFile())) {
                    List<String> names = new ArrayList<>();
                    Enumeration<JarEntry> en = jar.entries();
                    while (en.hasMoreElements()) {
                        String n = en.nextElement().getName();
                        if (n.startsWith("structures/") && n.endsWith(".json")) names.add(n);
                    }
                    Collections.sort(names);
                    for (String n : names) {
                        try (InputStream in = jar.getInputStream(jar.getJarEntry(n))) {
                            entries.add(new String[]{ n.substring("structures/".length()),
                                    new String(in.readAllBytes(), StandardCharsets.UTF_8) });
                        }
                    }
                }
            }
            for (String[] e : entries) {
                try {
                    reg.add(StructureDefinition.load(e[0], stripBom(e[1])));
                } catch (RuntimeException ex) {
                    System.err.println("[structures] skipping embedded " + e[0] + ": " + ex.getMessage());
                }
            }
            report(reg, entries.isEmpty() ? null : "embedded resources");
        } catch (Exception e) {
            System.err.println("[structures] embedded load failed: " + e.getMessage());
        }
    }

    private static String stripBom(String s) {
        return !s.isEmpty() && s.charAt(0) == 0xFEFF ? s.substring(1) : s;
    }

    private static void report(StructureRegistry reg, String source) {
        if (reg.count == 0 && source == null) {
            System.out.println("[structures] no definitions found - no structures will spawn");
            return;
        }
        System.out.println("[structures] loaded " + reg.count + " definition(s) from " + source + " in " + reg.groups.size() + " group(s), max radius " + reg.maxRadius);
    }
    private final Map<String, Group> groups = new LinkedHashMap<>();
    private int maxRadius;
    private int count;

    private void add(StructureDefinition def) {
        groups.computeIfAbsent(def.group, Group::new).members.add(def);
        maxRadius = Math.max(maxRadius, def.radius);
        count++;
    }

    public boolean isEmpty() { return groups.isEmpty(); }
    public int maxRadius() { return maxRadius; }
	
    public Spawn roll(long seed, TerrainGenerator terrain, int wx, int wz) {
        for (Group g : groups.values()) {
            StructureDefinition rules = g.rules();
            if (rules.chance <= 0) continue;

            long h = mix(seed, wx, wz, g.name);
            double r = ((h >>> 16) & 0xFFFF) / 65535.0;
            double chance = rules.chance;
			
            if (rules.forestChance >= 0) {
                double fc = rules.forestChance;
                double lo = Math.min(chance, fc);
                double hi = Math.max(chance, fc);
                if (r >= hi) continue;
                if (r >= lo && terrain.forestDensity(wx, wz) > 0.15)
                    chance = fc;
            }
            if (r >= chance) continue;

            int y = terrain.height(wx, wz);
            if (y < rules.minY || y > rules.maxY) continue;
            double temp = terrain.temperature(wx, wz);
            if (temp < rules.minTemp || temp > rules.maxTemp) continue;
            double hum = terrain.humidity(wx, wz);
            if (hum < rules.minHumidity || hum > rules.maxHumidity) continue;
            if (!rules.ground.isEmpty() && !rules.ground.contains(terrain.surfaceBlock(wx, wz, y))) continue;

            int vi = (int) (Long.remainderUnsigned(h >>> 32, g.members.size()));
            int rot = rules.rotate ? (int) ((h >>> 48) & 3) : 0;
            return new Spawn(g.members.get(vi), rot, y);
        }
        return null;
    }

    private static long mix(long seed, int wx, int wz, String group) {
        long h = seed ^ (group.hashCode() * 0x9E3779B97F4A7C15L);
        h ^= 2654435761L * wx + 40503L * wz;
        h = h * (h * h * 15731 + 789221) + 1376312589L;
        h ^= h >>> 29;
        return h * 0x2545F4914F6CDD1DL;
    }
}
