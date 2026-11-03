package net.openvoxel.engine.world;

 import net.openvoxel.engine.world.block.BlockState;
 import net.openvoxel.engine.world.block.BlockType;

/**
 * Multi-noise terrain generator (MC 1.18-style, simplified):
 *
 *  - continentalness: very large scale land/ocean shaping
 *  - erosion: large scale flat-vs-rugged control
 *  - ridged noise: sharp mountain ridges where erosion is low
 *  - domain warp: offsets the noise inputs so terrain doesn't look like
 *    straight noise gradients (bends coastlines, avoids grid-aligned hills)
 *  - temperature: latitude-free climate noise -> snow above a height line
 *
 * Height = spline-ish blend of the above; surface rules (grass/sand/snow,
 * soil depth, underwater gravel) apply per column. Trees are placed
 * deterministically per column and constrained to fit inside the chunk
 * (no cross-chunk writes needed).
 */
public class TerrainGenerator {

    private final PerlinNoise continental;
    private final PerlinNoise erosion;
    private final PerlinNoise ridged;
    private final PerlinNoise detail;
    private final PerlinNoise warp;
    private final PerlinNoise temperature;
    private final PerlinNoise humidity;  // second climate axis: desert vs forest
    private final PerlinNoise treeNoise; // tree placement jitter
    private final PerlinNoise lavaNoise; // surface lava pool placement
    private final PerlinNoise caveRegion; // regional cave density (2D, very slow)
    private final long seed; // world seed (tunnel stream derivation)
    /** Lava fills carved air up to this Y. */
    private static final int LAVA_LEVEL = 20;
    private final java.util.Random treeRand = new java.util.Random();

    /** Integral-column height memo. Worldgen queries the same columns over
     *  and over across chunk borders — carveTunnels alone re-derives 169
     *  origin heights per chunk, and structure rolls overlap pass-1 columns.
     *  height is a pure function of (seed, x, z), so a bounded LRU is exact.
     *  Synchronized: the client generates on its worker pool and the server
     *  on its streaming pool. */
    private final java.util.LinkedHashMap<Long, Integer> heightMemo =
            new java.util.LinkedHashMap<Long, Integer>(256, 0.75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<Long, Integer> eldest) {
                    return size() > 4096;
                }
            };
    /** Regional tunnel density memo (keyed by origin-chunk center column):
     *  every chunk re-derives the same 169 origin points. */
    private final java.util.LinkedHashMap<Long, Double> tunnelDensityMemo =
            new java.util.LinkedHashMap<Long, Double>(256, 0.75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<Long, Double> eldest) {
                    return size() > 4096;
                }
            };

    public static final int SEA_LEVEL = 92;

    // Height band constants (tuned against Chunk.HEIGHT = 512).
    private static final int DEEP_OCEAN_FLOOR = 40;
    private static final int OCEAN_FLOOR       = 62;
    private static final int BEACH_LOW         = SEA_LEVEL - 1;
    private static final int PLAINS            = 100;
    private static final int HILLS             = 130;
    private static final int MOUNTAIN_START    = 150;
    private static final int PEAK_MAX          = 240;

    public TerrainGenerator(long seed) {
        this.seed = seed;
        // Independent noise layers, seeded apart so they never correlate.
        this.continental = new PerlinNoise(seed ^ 0x9E3779B97F4A7C15L);
        this.erosion     = new PerlinNoise(seed ^ 0xC2B2AE3D27D4EB4FL);
        this.ridged      = new PerlinNoise(seed ^ 0x165667B19E3779F9L);
        this.detail      = new PerlinNoise(seed ^ 0x85EBCA6B2AE3D4EBL);
        this.warp        = new PerlinNoise(seed ^ 0x27D4EB2F165667C5L);
        this.temperature = new PerlinNoise(seed ^ 0x94D049BB133111EBL);
        this.humidity    = new PerlinNoise(seed ^ 0x51F15EED6A2C9B3DL);
        this.treeNoise   = new PerlinNoise(seed ^ 0x2545F4914F6DD7DCL);
        this.caveRegion  = new PerlinNoise(seed ^ 0x452821E638D01377L);
        this.lavaNoise   = new PerlinNoise(seed ^ 0x1C69B3F74AC4AE35L);
    }

    /** Continentalness in [-1, 1]: -1 deep ocean, +1 far inland. */
    double continentalness(double x, double z) {
        double wx = x + warp.fbm(x * 0.0015, z * 0.0015, 2, 2.0, 0.5) * 120;
        double wz = z + warp.fbm((x + 1000) * 0.0015, (z - 1000) * 0.0015, 2, 2.0, 0.5) * 120;
        return continental.fbm(wx * 0.00042, wz * 0.00042, 4, 2.0, 0.5);
    }

    /** Erosion in [-1, 1]: -1 rugged (mountains survive), +1 flat (plains). */
    double erosion(double x, double z) {
        return erosion.fbm(x * 0.0008, z * 0.0008, 3, 2.0, 0.5);
    }

    /** Ridged noise in [0, 1]: 1 on ridge lines, 0 between. */
    double ridged(double x, double z) {
        double n = ridged.fbm(x * 0.003, z * 0.003, 4, 2.0, 0.5);
        return 1.0 - Math.abs(n); // sharp crests where noise crosses 0
    }

    /** Small-scale detail in [-1, 1] — keeps plains from being flat planes. */
    double detail(double x, double z) {
        return detail.fbm(x * 0.02, z * 0.02, 2, 2.0, 0.5);
    }

    /** Temperature in [-1, 1] — climate noise for snow placement. */
    public double temperature(double x, double z) {
        // 0.00018 ≈ biomes several thousand blocks across.
        return temperature.fbm(x * 0.00018, z * 0.00018, 2, 2.0, 0.5);
    }

    /** Humidity in [-1, 1] — second climate axis (desert vs lush). */
    public double humidity(double x, double z) {
        return humidity.fbm(x * 0.00015, z * 0.00015, 2, 2.0, 0.5);
    }

    /** Biome for a column: climate + height window via the biome registry. */
    public Biome biomeAt(double x, double z, int h) {
        return BiomeRegistry.select(temperature(x, z), humidity(x, z), h);
    }

    /** Forest/vegetation density noise; > 0.15 = dense forest. Used by
     *  structure worldgen rules ("forestChance"). */
    public double forestDensity(double x, double z) {
        return treeNoise.fbm(x * 0.005, z * 0.005, 2, 2.0, 0.5);
    }

    /**
     * Base height for a column (top solid block y + 1, i.e. first air y).
     */
    public int height(double x, double z) {
        // Integral-column fast path: every worldgen caller passes integer
        // columns, and the same columns are re-derived across chunk borders
        // (tunnel origins alone re-run height 169× per chunk). Non-integral
        // callers (precipitation at a player position) skip the memo.
        if (x >= Integer.MIN_VALUE && x <= Integer.MAX_VALUE
                && z >= Integer.MIN_VALUE && z <= Integer.MAX_VALUE
                && x == (long) x && z == (long) z) {
            return heightMemoized((int) x, (int) z);
        }
        return heightUncached(x, z);
    }

    /** Memoized lookup for integer columns. The heavy fbm chain runs
     *  OUTSIDE the lock (two racing threads may compute the same value;
     *  the function is deterministic, so either answer is identical). */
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
        double cont = continentalness(x, z);
        double ero  = erosion(x, z);
        double ridge = ridged(x, z);
        double det  = detail(x, z);

        // Continental base: spline from deep ocean to inland plateau.
        double base;
        if (cont < -0.25) {
            // deep ocean -> ocean floor
            double t = (cont + 1.0) / 0.75; // 0 at -1, 1 at -0.25
            base = lerp(DEEP_OCEAN_FLOOR, OCEAN_FLOOR, smooth(t));
        } else if (cont < 0.02) {
            // coast: ocean floor -> beach -> plains
            double t = (cont + 0.25) / 0.27;
            base = lerp(OCEAN_FLOOR, PLAINS, smooth(t));
        } else {
            // inland: plains with a gentle rise
            double t = Math.min(1.0, cont / 0.6);
            base = lerp(PLAINS, PLAINS + 14, smooth(t));
        }

        // Mountains: only where erosion is low (rugged) AND continentalness
        // is inland. Ridged noise gives the crest lines.
        double mountainMask = clamp01((0.05 - ero) / 0.25) * clamp01((cont - 0.02) / 0.20);
        double mountain = mountainMask * Math.pow(ridge, 1.6) * (PEAK_MAX - MOUNTAIN_START);

        // Hills: mid-scale relief everywhere on land.
        double hillMask = clamp01((cont - 0.02) / 0.18);
        double hills = hillMask * (0.5 + 0.5 * ero) * (HILLS - PLAINS) * (0.5 + 0.5 * det);

        // Detail: small bumps, stronger on flat (eroded) land.
        double detailAmp = 2.0 + 5.0 * clamp01(ero);
        double bumps = det * detailAmp;

        double h = base + mountain + hills + bumps;
        // Shore ramp: heights within ±8 of sea level get pulled toward it,
        // strongest at the waterline and tapering to nothing at the band
        // edges — a smooth beach slope instead of a cliff into deep water.
        if (h > SEA_LEVEL - 8 && h < SEA_LEVEL + 8) {
            double d = (h - SEA_LEVEL) / 8.0;      // -1..1 across the band
            double pull = 1.0 - d * d;             // 1 at waterline, 0 at edges
            h = h - (h - SEA_LEVEL) * 0.75 * pull;
        }
        return clamp((int) Math.round(h), 2, Chunk.HEIGHT - 2);
    }

    /** Surface block type id for the top of a column at this height. */
    public int surfaceBlock(double x, double z, int h) {
        return biomeAt(x, z, h).surface.getId();
    }

    /** Sub-surface block (below the top): the biome's soil. */
    public int soilBlock(double x, double z, int h) {
        return biomeAt(x, z, h).soil.getId();
    }

    /** Deterministic per-column tree decision. Trees are chunk-local. */
    boolean hasTree(int wx, int wz, int h) {
        if (h <= SEA_LEVEL + 3 || h > 180) return false;
        if (temperature(wx, wz) < -0.25) return false; // no trees in snow
        // Density noise: forests vs sparse meadows.
        double forest = treeNoise.fbm(wx * 0.005, wz * 0.005, 2, 2.0, 0.5);
        double threshold = forest > 0.15 ? 0.055 : 0.012; // dense vs sparse
        // Hash the column: cheap, deterministic, no cross-column state.
        long hash = 2654435761L * wx + 40503L * wz;
        hash = hash * (hash * hash * 15731 + 789221) + 1376312589L;
        double r = ((hash >> 16) & 0xFFFF) / 65535.0;
        return r < threshold;
    }

    // ---- caves + lava ----

    /** Per-column cave context: every column-invariant computation hoisted
     *  out of the per-cell loop. Previously the chamber check rehashed 9
     *  grid cells per Y level (~900 hashes/column) and the ravine 2D noise
     *  was recomputed ~100× per column. */
    public static final class CaveColumn {
        /** Active chamber ellipsoids: [cx,cy,cz, 1/rx,1/ry,1/rz] each. */
        double[] chambers = new double[0];
        /** Regional cave density multiplier (0.3 .. 1.6): some areas are
         *  nearly solid, others are worm-eaten. */
        double density = 1.0;
    }

    /** Computes the cave context for one column. Called once per column. */
    CaveColumn caveColumn(int wx, int wz, int surfaceH) {
        CaveColumn cc = new CaveColumn();
        // Regional density: quadratic curve so quiet areas go nearly solid
        // (~0.25) while cave country gets dense (~1.7), over ~1000 blocks.
        double region = clamp01(0.5 + 0.5 * caveRegion.fbm(wx * 0.0016, wz * 0.0016, 2, 2.0, 0.5));
        cc.density = 0.2 + 2.0 * region * region;
        // Chambers whose footprint covers this column (3×3 grid cells,
        // hashed once per column instead of once per cell).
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
                int cy = 12 + (int) ((hash >>> 24) & 31);            // 12..43
                int rx, rz, ry;
                if (((hash >>> 33) & 3) == 0) {
                    // Big flat cavern (~1 in 4 chambers).
                    rx = 12 + (int) ((hash >>> 40) & 15);            // 12..27
                    rz = 12 + (int) ((hash >>> 48) & 15);
                    ry = 3 + (int) ((hash >>> 56) & 3);              // 3..6
                } else {
                    // Small pocket.
                    rx = 5 + (int) ((hash >>> 40) & 7);              // 5..11
                    rz = 5 + (int) ((hash >>> 48) & 7);
                    ry = 3 + (int) ((hash >>> 56) & 3);              // 3..6
                }
                // Column outside the ellipsoid footprint: never carves here.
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

    /** True if the solid cell (wx, y, wz) sits inside a chamber ellipsoid.
     *  Chambers are the room part of the cave system; the connecting
     *  passages are random-walk tunnels carved by {@link #carveTunnels}.
     *  Never opens bedrock, never breaches the surface. */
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

    /** Chamber grid cell size (blocks). One candidate chamber per cell. */
    private static final int CHAMBER_CELL = 48;

    /** Lava level for a carved cell: deep caves flood with lava. */
    boolean isCaveLava(int y) {
        return y >= 6 && y <= LAVA_LEVEL;
    }

    // ---- random-walk tunnels ----

    /** Origin-chunk radius a tunnel can reach. Tunnels run ≤ ~110 blocks,
     *  so a 6-chunk radius covers the wander with margin. */
    private static final int TUNNEL_RADIUS = 6;

    /** Deterministic per-chunk stream for tunnel generation. */
    private long tunnelSeed(int ocx, int ocz) {
        long s = seed * 0x5DEECE66DL;
        s ^= (long) ocx * 0x9E3779B97F4A7C15L;
        s ^= (long) ocz * 0xC2B2AE3D27D4EB4FL;
        return s * 6364136223846793005L + 1442695040888963407L;
    }

    /** Carves winding random-walk tunnels into the chunk (classic cave
     *  passages: meandering, tapering, forking, occasional rooms). Each
     *  chunk in a 6-chunk radius seeds its own tunnels deterministically,
     *  and every chunk re-derives and carves only the spheres that fall
     *  inside its own 16×16 footprint — so tunnels span chunk borders
     *  seamlessly. Called once per chunk after the terrain fill, before
     *  structures. {@code heights} is the chunk's surface-height array
     *  (x*16+z indexing) so the carver can stay buried without re-running
     *  the full height computation. */
    /** Regional tunnel density at an origin-chunk center, memoized: every
     *  chunk re-derives the same 169 origin points from its neighbors.
     *  Computed outside the lock like the height memo. */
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
                if (h <= SEA_LEVEL + 6) continue; // no tunnels under oceans
                double density = tunnelDensity(hcx, hcz);
                java.util.Random rng = new java.util.Random(tunnelSeed(ox, oz));
                // Quiet regions mostly skip tunnel generation entirely.
                if (rng.nextDouble() > density * 0.6) continue;
                int tunnels = 1 + rng.nextInt(1 + rng.nextInt(4)); // 1..4, weighted low
                for (int t = 0; t < tunnels; t++) {
                    carveTunnel(chunk, cx, cz, heights, ox, oz, h, rng);
                }
            }
        }
    }

    /** One tunnel's random walk. Starts in the origin chunk, meanders with
     *  slowly-drifting yaw/pitch, tapers at both ends, occasionally forks
     *  and (1 in 5) breaks the surface as an entrance. */
    private void carveTunnel(Chunk chunk, int cx, int cz, int[] heights,
                             int ox, int oz, int surfaceHint, java.util.Random rng) {
        double x = ox * 16 + 8 + (rng.nextDouble() - 0.5) * 12;
        double z = oz * 16 + 8 + (rng.nextDouble() - 0.5) * 12;
        double y = 14 + rng.nextDouble() * Math.max(10, surfaceHint - 30);
        float yaw = rng.nextFloat() * (float) (Math.PI * 2);
        float pitch = (rng.nextFloat() - 0.5f) * 0.5f;
        int length = 70 + rng.nextInt(90); // ~55..130 blocks of travel
        double baseR = 1.2 + rng.nextDouble() * 1.8; // 1.2..3.0
        boolean breacher = rng.nextInt(5) == 0; // may open to the surface
        if (rng.nextInt(4) == 0) {
            carveSphere(chunk, cx, cz, heights, x, y, z, baseR * 2.6, false); // entry room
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
            // Wide in the middle, pinched at both ends.
            double r = baseR * (0.6 + 0.6 * Math.sin(Math.PI * i / (double) length));
            carveSphere(chunk, cx, cz, heights, x, y, z, r, breacher);
            if (rng.nextInt(28) == 0) {
                yaw += (rng.nextBoolean() ? 1 : -1) * (0.6f + rng.nextFloat() * 0.8f);
            }
        }
    }

    // ---- ores ----

    /** One ore's generation parameters: veins per chunk, blocks per vein,
     *  and the Y window it can appear in. */
    private static final class OreSpec {
        final int blockId, veins, size, minY, maxY;
        OreSpec(int blockId, int veins, int size, int minY, int maxY) {
            this.blockId = blockId; this.veins = veins; this.size = size;
            this.minY = minY; this.maxY = maxY;
        }
    }

    /** Vein table, common → rare. Counts/sizes follow MC's progression:
     *  coal everywhere, iron mid-depth, the good stuff deep and scarce. */
    private static final OreSpec[] ORES = {
        new OreSpec(BlockType.COAL_ORE.getId(),     20, 10,  8, 120),
        new OreSpec(BlockType.COPPER_ORE.getId(),   10,  8,  8,  80),
        new OreSpec(BlockType.IRON_ORE.getId(),     12,  6,  8,  64),
        new OreSpec(BlockType.REDSTONE_ORE.getId(),  6,  5,  8,  22),
        new OreSpec(BlockType.GOLD_ORE.getId(),      3,  5,  8,  32),
        new OreSpec(BlockType.LAPIS_ORE.getId(),     2,  4,  8,  32),
        new OreSpec(BlockType.DIAMOND_ORE.getId(),   1,  5,  8,  18),
        new OreSpec(BlockType.EMERALD_ORE.getId(),   1,  2, 60, 140),
    };

    /** Sprinkles ore veins through the chunk's stone body. Each vein is a
     *  short random walk from a random starting cell — organic little
     *  clusters rather than cubes. Only plain STONE is replaced, so veins
     *  never overwrite caves, liquids, dirt, or each other's rarer ores
     *  (later walks can cross earlier veins without harm). Deterministic
     *  per (seed, chunk, ore) — the same chunk regenerates identically.
     *  Called once per chunk after tunnel carving. */
    public void placeOres(Chunk chunk, int cx, int cz) {
        for (int o = 0; o < ORES.length; o++) {
            OreSpec spec = ORES[o];
            java.util.Random rng = new java.util.Random(
                    tunnelSeed(cx, cz) ^ (0x27D4EB2F165667C5L * (o + 1)));
            for (int v = 0; v < spec.veins; v++) {
                placeVein(chunk, rng, spec);
            }
        }
    }

    private static void placeVein(Chunk chunk, java.util.Random rng, OreSpec spec) {
        int x = rng.nextInt(16);
        int z = rng.nextInt(16);
        int y = spec.minY + rng.nextInt(spec.maxY - spec.minY + 1);
        int blocks = 2 + rng.nextInt(spec.size); // 2..size+1 per vein
        for (int i = 0; i < blocks; i++) {
            if (BlockState.typeId(chunk.getState(x, y, z)) == BlockType.STONE.getId()) {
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

    /** Carves one vertically-flattened ellipsoid into the chunk, clipped to
     *  the chunk's footprint. Stays below the surface (unless the tunnel is
     *  a breacher), never carves water/lava cells (no draining), never
     *  touches the bedrock band, and floods deep carves with lava. */
    private void carveSphere(Chunk chunk, int cx, int cz, int[] heights,
                             double x, double y, double z, double r, boolean breacher) {
        int x0 = Math.max(0, (int) Math.floor(x - r) - cx * 16);
        int x1 = Math.min(15, (int) Math.ceil(x + r) - cx * 16);
        int z0 = Math.max(0, (int) Math.floor(z - r) - cz * 16);
        int z1 = Math.min(15, (int) Math.ceil(z + r) - cz * 16);
        if (x0 > x1 || z0 > z1) return; // sphere never touches this chunk
        double ry = r * 0.8; // flatter than wide: walkable floors
        int y0 = Math.max(7, (int) Math.floor(y - ry));
        int y1 = (int) Math.ceil(y + ry);
        for (int lx = x0; lx <= x1; lx++) {
            double dx = cx * 16 + lx - x;
            for (int lz = z0; lz <= z1; lz++) {
                double dz = cz * 16 + lz - z;
                int h = heights[lx * 16 + lz];
                if (h <= SEA_LEVEL + 1) continue; // never carve underwater columns
                double dSq2 = dx * dx + dz * dz;
                for (int yy = y0; yy <= y1; yy++) {
                    if (yy > h - (breacher ? 2 : 4)) continue;
                    double dy = (yy - y) / 0.8;
                    if (dSq2 + dy * dy > r * r) continue;
                    long cur = chunk.getState(lx, yy, lz);
                    if (cur == BlockType.WATER.getId() || cur == BlockType.LAVA.getId()) continue;
                    chunk.setState(lx, yy, lz,
                            yy <= LAVA_LEVEL ? BlockType.LAVA.getId() : 0);
                }
            }
        }
    }

    /** Lava pool field in [-1, 1]: spatially coherent noise so pools form
     *  blobs a few blocks across. High positive values = inside a pool. */
    private double poolField(int wx, int wz) {
        return lavaNoise.fbm(wx * 0.045, wz * 0.045, 2, 2.0, 0.5);
    }

    /** Pool depth (blocks to dig below surface) for a column, 0 = no pool.
     *  Only on high terrain, never in ocean/forest/snow. Bowl-shaped: deeper
     *  toward the blob centre. */
    int poolDepth(int wx, int wz, int h) {
        return poolDepth(wx, wz, h, temperature(wx, wz));
    }

    /** Overload taking the column's precomputed temperature — generateChunk
     *  already derives it once per column for the biome lookup, so this
     *  saves one temperature fbm (2 octaves) per column. */
    int poolDepth(int wx, int wz, int h, double temp) {
        if (h < HILLS + 4) return 0;
        if (temp < -0.25) return 0;
        if (treeNoise.fbm(wx * 0.005, wz * 0.005, 2, 2.0, 0.5) > 0.15) return 0;
        double p = poolField(wx, wz);
        if (p < 0.62) return 0;
        return Math.min(4, 1 + (int) ((p - 0.62) * 40));  // 1..4 blocks deep
    }

    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }
    private static double smooth(double t) { return t * t * (3 - 2 * t); }
    private static double clamp01(double v) { return v < 0 ? 0 : (v > 1 ? 1 : v); }
    private static int clamp(int v, int min, int max) { return v < min ? min : (v > max ? max : v); }
}
