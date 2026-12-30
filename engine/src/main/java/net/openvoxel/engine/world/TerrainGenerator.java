package net.openvoxel.engine.world;

import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.Block;

public class TerrainGenerator {

    private final PerlinNoise continental;
    private final PerlinNoise erosion;
    private final PerlinNoise ridged;
    private final PerlinNoise detail;
    private final PerlinNoise warp;
    private final PerlinNoise temperature;
    private final PerlinNoise humidity;
    private final PerlinNoise treeNoise;
    private final PerlinNoise pondNoise;
    private final PerlinNoise hillNoise;
    private final PerlinNoise shoreNoise;
    private final PerlinNoise caveRegion;
    private final long seed;
    private static final int LAVA_LEVEL = 20;

    private final java.util.LinkedHashMap<Long, Integer> heightMemo =
            new java.util.LinkedHashMap<Long, Integer>(256, 0.75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<Long, Integer> eldest) {
                    return size() > 4096;
                }
            };

    private final java.util.LinkedHashMap<Long, Double> tunnelDensityMemo =
            new java.util.LinkedHashMap<Long, Double>(256, 0.75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<Long, Double> eldest) {
                    return size() > 4096;
                }
            };

    public static final int SEA_LEVEL = 92;

    private static final int DEEP_OCEAN_FLOOR = 40;
    private static final int OCEAN_FLOOR = 62;
    private static final int PLAINS = 100;
    private static final int LAND_RISE = 10;
    private static final int PEAK_MAX = 240;

    private static final double POND_T = 0.28;
    private static final double POND_RIM = 0.10;

    private static final int CHAMBER_CELL = 48;
    private static final int TUNNEL_RADIUS = 6;

    public TerrainGenerator(long seed) {
        this.seed = seed;
        this.continental = new PerlinNoise(seed ^ 0x9E3779B97F4A7C15L);
        this.erosion     = new PerlinNoise(seed ^ 0xC2B2AE3D27D4EB4FL);
        this.ridged      = new PerlinNoise(seed ^ 0x165667B19E3779F9L);
        this.detail      = new PerlinNoise(seed ^ 0x85EBCA6B2AE3D4EBL);
        this.warp        = new PerlinNoise(seed ^ 0x27D4EB2F165667C5L);
        this.temperature = new PerlinNoise(seed ^ 0x94D049BB133111EBL);
        this.humidity    = new PerlinNoise(seed ^ 0x51F15EED6A2C9B3DL);
        this.treeNoise   = new PerlinNoise(seed ^ 0x2545F4914F6DD7DCL);
        this.pondNoise   = new PerlinNoise(seed ^ 0x1C69B3F74AC4AE35L);
        this.hillNoise   = new PerlinNoise(seed ^ 0x7A4B2E1D9C3F5A61L);
        this.shoreNoise  = new PerlinNoise(seed ^ 0x3C6EF372FE94F82BL);
        this.caveRegion  = new PerlinNoise(seed ^ 0x452821E638D01377L);
    }

    double continentalness(double x, double z) {
        double wx = x + warp.fbm(x * 0.0015, z * 0.0015, 2, 2.0, 0.5) * 120;
        double wz = z + warp.fbm((x + 1000) * 0.0015, (z - 1000) * 0.0015, 2, 2.0, 0.5) * 120;
        return continental.fbm(wx * 0.00042, wz * 0.00042, 4, 2.0, 0.5);
    }

    double erosion(double x, double z) {
        return erosion.fbm(x * 0.0008, z * 0.0008, 3, 2.0, 0.5);
    }

    double ridged(double x, double z) {
        double n = ridged.fbm(x * 0.0022, z * 0.0022, 4, 2.0, 0.5);
        return clamp01(1.0 - Math.sqrt(n * n + 0.0025));
    }

    double hilliness(double x, double z) {
        double n = hillNoise.fbm(x * 0.0018, z * 0.0018, 2, 2.0, 0.5);
        return clamp01(0.5 + 0.9 * n);
    }

    public double temperature(double x, double z) {
        return temperature.fbm(x * 0.00035, z * 0.00035, 2, 2.0, 0.5);
    }

    public double humidity(double x, double z) {
        return humidity.fbm(x * 0.00030, z * 0.00030, 2, 2.0, 0.5);
    }

    private double pondField(double x, double z) {
        return pondNoise.fbm(x * 0.0026, z * 0.0026, 2, 2.0, 0.5);
    }

    private int beachTop(double x, double z) {
        double n = shoreNoise.fbm(x * 0.018, z * 0.018, 2, 2.0, 0.5);
        return SEA_LEVEL + 1 + (int) Math.round(2.0 + 2.0 * n);
    }

    public double forestDensity(double x, double z) {
        return treeNoise.fbm(x * 0.005, z * 0.005, 2, 2.0, 0.5);
    }

    private static final class Shape {
        double cont, ero, base, land, hill, pond;
        int pondLevel = -1;
        int pondState;
    }

    private Shape shape(double x, double z) {
        Shape s = new Shape();
        s.cont = continentalness(x, z);
        s.ero  = erosion(x, z);
        s.base = baseHeight(s.cont);
        s.land = smoothstep(0.02, 0.12, s.cont);
        s.hill = hilliness(x, z);
        s.pond = pondField(x, z);
        s.pond -= 0.35 * smoothstep(0.35, 0.65, s.hill);
        s.pond -= 0.35 * (1.0 - smoothstep(0.55, 0.75, s.land));
        s.pond -= 0.35 * (1.0 - smoothstep(SEA_LEVEL + 4, SEA_LEVEL + 8, s.base));
        s.pondLevel = pondLevel(s);
        return s;
    }

    private static double baseHeight(double cont) {
        if (cont < -0.25) {
            return lerp(DEEP_OCEAN_FLOOR, OCEAN_FLOOR, smooth(clamp01((cont + 1.0) / 0.75)));
        }
        if (cont < 0.02) {
            return lerp(OCEAN_FLOOR, PLAINS, smooth(clamp01((cont + 0.25) / 0.27)));
        }
        return lerp(PLAINS, PLAINS + LAND_RISE, smooth(clamp01(cont / 0.6)));
    }

    private int pondLevel(Shape s) {
        if (s.pond < POND_T - POND_RIM) return -1;
        return (int) Math.round(s.base) - 1;
    }

    private int shapeHeight(Shape s, double x, double z) {
        double hillShape = hillNoise.fbm(x * 0.0032, z * 0.0032, 2, 2.0, 0.5);
        double hills = s.land * (2.0 + 18.0 * s.hill) * (0.5 + 0.5 * hillShape);

        double mMask = smoothstep(0.10, -0.20, s.ero) * smoothstep(0.04, 0.22, s.cont);
        double mountain = mMask * Math.pow(ridged(x, z), 1.7) * (PEAK_MAX - PLAINS - LAND_RISE);

        double det = detail.fbm(x * 0.011, z * 0.011, 2, 2.0, 0.5);
        double bumps = det * (1.2 + 2.2 * clamp01(s.ero)) * s.land;

        double h = s.base + hills + mountain + bumps;

        double d = (h - SEA_LEVEL) / 7.0;
        if (d > -1.0 && d < 1.0) {
            h -= (h - SEA_LEVEL) * 0.7 * (1.0 - d * d);
        }

        if (s.pondLevel > 0) {
            if (s.pond > POND_T) {
                double t = clamp01((s.pond - POND_T) / (1.0 - POND_T));
                double depth = 1.0 + 3.0 * smooth(clamp01(t * 1.6));
                h = s.pondLevel - depth;
                s.pondState = 2;
            } else {
                double edge = smooth(clamp01((s.pond - (POND_T - POND_RIM)) / POND_RIM));
                h = lerp(h, s.pondLevel + 1.0, edge);
                if (edge > 0.45) s.pondState = 1;
            }
        }
        return clamp((int) Math.round(h), 2, Chunk.HEIGHT - 2);
    }

    public int height(double x, double z) {
        if (x >= Integer.MIN_VALUE && x <= Integer.MAX_VALUE
                && z >= Integer.MIN_VALUE && z <= Integer.MAX_VALUE
                && x == (long) x && z == (long) z) {
            return heightMemoized((int) x, (int) z);
        }
        return heightUncached(x, z);
    }

    private int heightMemoized(int xi, int zi) {
        final long key = (((long) xi) << 32) | (zi & 0xffffffffL);
        synchronized (heightMemo) {
            Integer hit = heightMemo.get(key);
            if (hit != null) return hit;
        }
        int h = heightUncached(xi, zi);
        synchronized (heightMemo) {
            heightMemo.put(key, h);
        }
        return h;
    }

    private int heightUncached(double x, double z) {
        return shapeHeight(shape(x, z), x, z);
    }

    public static final class Column {
        public int height;
        public int waterLevel = -1;
        public int surface;
        public int soil;
        public Biome biome;
        public double temp;
    }

    public Column column(int wx, int wz) {
        Shape s = shape(wx, wz);
        int h = shapeHeight(s, wx, wz);
        double temp = temperature(wx, wz);
        double hum = humidity(wx, wz);

        Column c = new Column();
        c.height = h;
        c.waterLevel = -1;
        c.temp = temp;

        if (h <= SEA_LEVEL) {
            c.waterLevel = SEA_LEVEL;
            c.biome = BiomeRegistry.select(temp, hum, h, s.hill, beachTop(wx, wz));
            c.surface = c.biome.surface.getId();
            c.soil = c.biome.soil.getId();
            return c;
        }

        if (s.pondState == 2) {
            c.waterLevel = s.pondLevel;
            c.biome = BiomeRegistry.select(temp, hum, h, s.hill, beachTop(wx, wz));
            c.surface = BlockRegistry.SAND.getId();
            c.soil = BlockRegistry.SAND.getId();
            return c;
        }

        if (s.pondState == 1) {
            c.biome = BiomeRegistry.select(temp, hum, h, s.hill, beachTop(wx, wz));
            c.surface = temp < BiomeRegistry.SNOW_TEMP ? BlockRegistry.SNOW.getId() : BlockRegistry.SAND.getId();
            c.soil = BlockRegistry.SAND.getId();
            return c;
        }

        int bt = beachTop(wx, wz);
        if (h <= bt) {
            c.biome = temp < BiomeRegistry.SNOW_TEMP ? BiomeRegistry.SNOWY_BEACH : BiomeRegistry.BEACH;
            c.surface = c.biome.surface.getId();
            c.soil = c.biome.soil.getId();
            return c;
        }

        c.biome = h >= BiomeRegistry.PEAK_Y
                ? BiomeRegistry.SNOWY_PEAKS
                : landBiome(wx, wz, temp, hum, s.hill);
        c.surface = c.biome.surface.getId();
        c.soil = c.biome.soil.getId();
        return c;
    }

    public int waterBlock(double temp) {
        return BlockRegistry.WATER.getId();
    }

    private Biome landBiome(int wx, int wz, double temp, double hum, double hill) {
        BiomeRegistry.Climate cl = BiomeRegistry.climate(temp, hum);
        double r = hash01(wx >> 2, wz >> 2);
        Biome base;
        if (r < cl.snowy) base = BiomeRegistry.SNOWY;
        else if (r < cl.snowy + cl.desert) base = BiomeRegistry.DESERT;
        else base = BiomeRegistry.PLAINS;
        return hill >= BiomeRegistry.HILLS_AT ? BiomeRegistry.hilly(base) : base;
    }

    public Biome biomeAt(double x, double z, int h) {
        int wx = (int) Math.floor(x), wz = (int) Math.floor(z);
        return BiomeRegistry.select(temperature(x, z), humidity(x, z), h,
                hilliness(x, z), beachTop(wx, wz));
    }

    public int surfaceBlock(double x, double z, int h) {
        int wx = (int) Math.floor(x), wz = (int) Math.floor(z);
        Column c = column(wx, wz);
        if (c.height == h) return c.surface;
        return biomeAt(x, z, h).surface.getId();
    }

    public int soilBlock(double x, double z, int h) {
        return biomeAt(x, z, h).soil.getId();
    }

    private static double hash01(int wx, int wz) {
        long h = 2654435761L * wx + 40503L * wz;
        h = h * (h * h * 15731 + 789221) + 1376312589L;
        return ((h >>> 40) & 0xFFFFFF) / (double) 0x1000000;
    }

    boolean hasTree(int wx, int wz, int h) {
        if (h <= SEA_LEVEL + 3 || h > 180) return false;
        if (temperature(wx, wz) < -0.25) return false;

        double forest = treeNoise.fbm(wx * 0.005, wz * 0.005, 2, 2.0, 0.5);
        double threshold = forest > 0.15 ? 0.055 : 0.012;
        long hash = 2654435761L * wx + 40503L * wz;
        hash = hash * (hash * hash * 15731 + 789221) + 1376312589L;
        double r = ((hash >> 16) & 0xFFFF) / 65535.0;
        return r < threshold;
    }

    public static final class CaveColumn {
        double[] chambers = new double[0];
        double density = 1.0;
    }

    CaveColumn caveColumn(int wx, int wz, int surfaceH) {
        CaveColumn cc = new CaveColumn();
        double region = clamp01(0.5 + 0.5 * caveRegion.fbm(wx * 0.0016, wz * 0.0016, 2, 2.0, 0.5));
        cc.density = 0.2 + 2.0 * region * region;

        int gx = Math.floorDiv(wx, CHAMBER_CELL);
        int gz = Math.floorDiv(wz, CHAMBER_CELL);
        double chamberChance = Math.min(0.30, 0.15 * cc.density);
        double[] tmp = new double[9 * 6];
        int n = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                long hash = 2654435761L * (gx + dx) + 40503L * (gz + dz);
                hash = hash * (hash * hash * 15731 + 789221) + 1376312589L;
                if (((hash >>> 32) & 0xFF) / 255.0 > chamberChance) continue;
                int cx = (gx + dx) * CHAMBER_CELL + 8 + (int) ((hash >>> 8) & 31);
                int cz = (gz + dz) * CHAMBER_CELL + 8 + (int) ((hash >>> 16) & 31);
                int cy = 12 + (int) ((hash >>> 24) & 31);
                int rx, rz, ry;
                if (((hash >>> 33) & 3) == 0) {
                    rx = 12 + (int) ((hash >>> 40) & 15);
                    rz = 12 + (int) ((hash >>> 48) & 15);
                    ry = 3 + (int) ((hash >>> 56) & 3);
                } else {
                    rx = 5 + (int) ((hash >>> 40) & 7);
                    rz = 5 + (int) ((hash >>> 48) & 7);
                    ry = 3 + (int) ((hash >>> 56) & 3);
                }

                if (Math.abs(wx - cx) > rx || Math.abs(wz - cz) > rz) continue;
                tmp[n * 6]     = cx;
                tmp[n * 6 + 1] = cy;
                tmp[n * 6 + 2] = cz;
                tmp[n * 6 + 3] = 1.0 / rx;
                tmp[n * 6 + 4] = 1.0 / ry;
                tmp[n * 6 + 5] = 1.0 / rz;
                n++;
            }
        }
        cc.chambers = java.util.Arrays.copyOf(tmp, n * 6);
        return cc;
    }

    boolean isCave(CaveColumn cc, int wx, int y, int wz, int surfaceH) {
        if (y < 6 || y > surfaceH - 1) return false;
        if (y > surfaceH - 4) return false;

        double[] ch = cc.chambers;
        for (int i = 0; i < ch.length; i += 6) {
            double ex = (wx - ch[i]) * ch[i + 3];
            double ey = (y - ch[i + 1]) * ch[i + 4];
            double ez = (wz - ch[i + 2]) * ch[i + 5];
            if (ex * ex + ey * ey + ez * ez < 1.0) return true;
        }
        return false;
    }

    boolean isCaveLava(int y) {
        return y >= 6 && y <= LAVA_LEVEL;
    }

    private long tunnelSeed(int ocx, int ocz) {
        long s = seed * 0x5DEECE66DL;
        s ^= (long) ocx * 0x9E3779B97F4A7C15L;
        s ^= (long) ocz * 0xC2B2AE3D27D4EB4FL;
        return s * 6364136223846793005L + 1442695040888963407L;
    }

    private double tunnelDensity(int hcx, int hcz) {
        final long key = (((long) hcx) << 32) | (hcz & 0xffffffffL);
        synchronized (tunnelDensityMemo) {
            Double hit = tunnelDensityMemo.get(key);
            if (hit != null) return hit;
        }
        double region = clamp01(0.5 + 0.5 * caveRegion.fbm(hcx * 0.0016, hcz * 0.0016, 2, 2.0, 0.5));
        double density = 0.2 + 2.0 * region * region;
        synchronized (tunnelDensityMemo) {
            tunnelDensityMemo.put(key, density);
        }
        return density;
    }

    public void carveTunnels(Chunk chunk, int cx, int cz, int[] heights) {
        for (int ox = cx - TUNNEL_RADIUS; ox <= cx + TUNNEL_RADIUS; ox++) {
            for (int oz = cz - TUNNEL_RADIUS; oz <= cz + TUNNEL_RADIUS; oz++) {
                int hcx = ox * 16 + 8, hcz = oz * 16 + 8;
                int h = height(hcx, hcz);

                if (h <= SEA_LEVEL + 6) continue;
                double density = tunnelDensity(hcx, hcz);
                java.util.Random rng = new java.util.Random(tunnelSeed(ox, oz));

                if (rng.nextDouble() > density * 0.6) continue;
                int tunnels = 1 + rng.nextInt(1 + rng.nextInt(4));
                for (int t = 0; t < tunnels; t++) {
                    carveTunnel(chunk, cx, cz, heights, ox, oz, h, rng);
                }
            }
        }
    }

    private void carveTunnel(Chunk chunk, int cx, int cz, int[] heights,
                             int ox, int oz, int surfaceHint, java.util.Random rng) {
        double x = ox * 16 + 8 + (rng.nextDouble() - 0.5) * 12;
        double z = oz * 16 + 8 + (rng.nextDouble() - 0.5) * 12;
        double y = 14 + rng.nextDouble() * Math.max(10, surfaceHint - 30);
        float yaw = rng.nextFloat() * (float) (Math.PI * 2);
        float pitch = (rng.nextFloat() - 0.5f) * 0.5f;
        int length = 70 + rng.nextInt(90);
        double baseR = 1.2 + rng.nextDouble() * 1.8;
        boolean breacher = rng.nextInt(5) == 0;
        if (rng.nextInt(4) == 0) {
            carveSphere(chunk, cx, cz, heights, x, y, z, baseR * 2.6, false);
        }
        for (int i = 0; i < length; i++) {
            yaw += (rng.nextFloat() - 0.5f) * 0.7f;
            pitch += (rng.nextFloat() - 0.5f) * 0.25f;
            if (pitch < -0.6f) pitch = -0.6f;
            if (pitch > 0.6f) pitch = 0.6f;
            x += Math.cos(yaw) * 0.8;
            z += Math.sin(yaw) * 0.8;
            y += Math.sin(pitch) * 1.1;
            if (y < 12) y = 12;
            double maxY = surfaceHint - 5;
            if (y > maxY) y = maxY;
            double r = baseR * (0.6 + 0.6 * Math.sin(Math.PI * i / (double) length));
            carveSphere(chunk, cx, cz, heights, x, y, z, r, breacher);
            if (rng.nextInt(28) == 0) {
                yaw += (rng.nextBoolean() ? 1 : -1) * (0.6f + rng.nextFloat() * 0.8f);
            }
        }
    }

    private static final class OreSpec {
        final int blockId, veins, size, minY, maxY;
        OreSpec(int blockId, int veins, int size, int minY, int maxY) {
            this.blockId = blockId; this.veins = veins; this.size = size;
            this.minY = minY; this.maxY = maxY;
        }
    }

    private static final OreSpec[] ORES = {
        new OreSpec(BlockRegistry.COAL_ORE.getId(), 20, 10,  8, 120),
        new OreSpec(BlockRegistry.COPPER_ORE.getId(), 10,  8,  8,  80),
        new OreSpec(BlockRegistry.IRON_ORE.getId(), 12,  6,  8,  64),
        new OreSpec(BlockRegistry.REDSTONE_ORE.getId(), 6,  5,  8,  22),
        new OreSpec(BlockRegistry.GOLD_ORE.getId(), 3,  5,  8,  32),
        new OreSpec(BlockRegistry.LAPIS_ORE.getId(), 2,  4,  8,  32),
        new OreSpec(BlockRegistry.DIAMOND_ORE.getId(), 1,  5,  8,  18),
        new OreSpec(BlockRegistry.EMERALD_ORE.getId(), 1,  2, 60, 140),
    };

    public void placeOres(Chunk chunk, int cx, int cz) {
        for (int o = 0; o < ORES.length; o++) {
            OreSpec spec = ORES[o];
            java.util.Random rng = new java.util.Random(tunnelSeed(cx, cz) ^ (0x27D4EB2F165667C5L * (o + 1)));
            for (int v = 0; v < spec.veins; v++) {
                placeVein(chunk, rng, spec);
            }
        }
    }

    private static void placeVein(Chunk chunk, java.util.Random rng, OreSpec spec) {
        int x = rng.nextInt(16);
        int z = rng.nextInt(16);
        int y = spec.minY + rng.nextInt(spec.maxY - spec.minY + 1);
        int blocks = 2 + rng.nextInt(spec.size);
        for (int i = 0; i < blocks; i++) {
            if (BlockState.typeId(chunk.getState(x, y, z)) == BlockRegistry.STONE.getId()) {
                chunk.setState(x, y, z, BlockState.make(spec.blockId));
            }
            x += rng.nextInt(3) - 1;
            y += rng.nextInt(3) - 1;
            z += rng.nextInt(3) - 1;
            if (x < 0) x = 0; else if (x > 15) x = 15;
            if (z < 0) z = 0; else if (z > 15) z = 15;
            if (y < spec.minY) y = spec.minY; else if (y > spec.maxY) y = spec.maxY;
        }
    }

    private void carveSphere(Chunk chunk, int cx, int cz, int[] heights,
                             double x, double y, double z, double r, boolean breacher) {
        int x0 = Math.max(0, (int) Math.floor(x - r) - cx * 16);
        int x1 = Math.min(15, (int) Math.ceil(x + r) - cx * 16);
        int z0 = Math.max(0, (int) Math.floor(z - r) - cz * 16);
        int z1 = Math.min(15, (int) Math.ceil(z + r) - cz * 16);

        if (x0 > x1 || z0 > z1) return;

        double ry = r * 0.8;
        int y0 = Math.max(7, (int) Math.floor(y - ry));
        int y1 = (int) Math.ceil(y + ry);

        for (int lx = x0; lx <= x1; lx++) {
            double dx = cx * 16 + lx - x;
            for (int lz = z0; lz <= z1; lz++) {
                double dz = cz * 16 + lz - z;
                int h = heights[lx * 16 + lz];
                if (h <= SEA_LEVEL + 1) continue;
                double dSq2 = dx * dx + dz * dz;
                for (int yy = y0; yy <= y1; yy++) {
                    if (yy > h - (breacher ? 2 : 4)) continue;
                    double dy = (yy - y) / 0.8;
                    if (dSq2 + dy * dy > r * r) continue;
                    long cur = chunk.getState(lx, yy, lz);
                    if (cur == BlockRegistry.WATER.getId() || cur == BlockRegistry.LAVA.getId()) continue;
                    chunk.setState(lx, yy, lz,
                            yy <= LAVA_LEVEL ? BlockRegistry.LAVA.getId() : 0);
                }
            }
        }
    }

    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }
    private static double smooth(double t) { return t * t * (3 - 2 * t); }
    private static double clamp01(double v) { return v < 0 ? 0 : (v > 1 ? 1 : v); }
    private static int clamp(int v, int min, int max) { return v < min ? min : (v > max ? max : v); }

    private static double smoothstep(double e0, double e1, double x) {
        double t = (x - e0) / (e1 - e0);
        if (t < 0) t = 0; else if (t > 1) t = 1;
        return t * t * (3 - 2 * t);
    }
}
