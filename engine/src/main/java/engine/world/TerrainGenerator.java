package engine.world;

import engine.world.block.BlockType;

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
    private final PerlinNoise treeNoise; // tree placement jitter
    private final PerlinNoise caveNoise; // 3D cave carving
    private final PerlinNoise lavaNoise; // surface lava pool placement

    private final PerlinNoise caveNoise2; // second spaghetti field (intersection)
    private final PerlinNoise ravineNoise; // 2D ravine slots
    /** Lava fills carved air up to this Y. */
    private static final int LAVA_LEVEL = 20;
    private final java.util.Random treeRand = new java.util.Random();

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
        // Independent noise layers, seeded apart so they never correlate.
        this.continental = new PerlinNoise(seed ^ 0x9E3779B97F4A7C15L);
        this.erosion     = new PerlinNoise(seed ^ 0xC2B2AE3D27D4EB4FL);
        this.ridged      = new PerlinNoise(seed ^ 0x165667B19E3779F9L);
        this.detail      = new PerlinNoise(seed ^ 0x85EBCA6B2AE3D4EBL);
        this.warp        = new PerlinNoise(seed ^ 0x27D4EB2F165667C5L);
        this.temperature = new PerlinNoise(seed ^ 0x94D049BB133111EBL);
        this.treeNoise   = new PerlinNoise(seed ^ 0x2545F4914F6DD7DCL);
        this.caveNoise   = new PerlinNoise(seed ^ 0x3C79AC492BA7B653L);
        this.caveNoise2  = new PerlinNoise(seed ^ 0x9E3779B185EBCA87L);
        this.ravineNoise = new PerlinNoise(seed ^ 0xD1B54A32D192ED03L);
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
    double temperature(double x, double z) {
        return temperature.fbm(x * 0.0006, z * 0.0006, 2, 2.0, 0.5);
    }

    /**
     * Base height for a column (top solid block y + 1, i.e. first air y).
     */
    public int height(double x, double z) {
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
        if (h <= SEA_LEVEL + 1) return BlockType.SAND.getId();          // beach + shallow
        if (h <= SEA_LEVEL + 3) return BlockType.SAND.getId();           // dune line
        boolean cold = temperature(x, z) < -0.25 || h > 200;
        if (cold) return BlockType.SNOWY_GRASS.getId();
        return BlockType.GRASS.getId();
    }

    /** Sub-surface block (below the top): dirt normally, sand near water. */
    public int soilBlock(double x, double z, int h) {
        if (h <= SEA_LEVEL + 3) return BlockType.SAND.getId();
        return BlockType.DIRT.getId();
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
        int ravineFloor = Integer.MAX_VALUE; // carve y >= floor (MAX = no ravine)
        /** Active chamber ellipsoids: [cx,cy,cz, 1/rx,1/ry,1/rz] each. */
        double[] chambers = new double[0];
        /** Shaft field samplers: cache Y-lattice rows across the column. */
        PerlinNoise.ColumnSampler shaft1, shaft2;
    }

    /** Computes the cave context for one column. Called once per column. */
    CaveColumn caveColumn(int wx, int wz, int surfaceH) {
        CaveColumn cc = new CaveColumn();
        if (surfaceH > SEA_LEVEL + 2) {
            double rv = ravineNoise.noise(wx * 0.006, wz * 0.006);
            double arv = Math.abs(rv);
            if (arv < 0.01) {
                double t = 1.0 - (arv / 0.01) * (arv / 0.01); // 1 center → 0 edge
                int depth = 25 + (int) (30 * (0.5 + 0.5 * ravineNoise.noise(wx * 0.02 + 500, wz * 0.02 - 500)));
                cc.ravineFloor = Math.max(15, surfaceH - (int) (depth * Math.sqrt(t)));
            }
        }
        // Chambers whose footprint covers this column (3×3 grid cells,
        // hashed once per column instead of once per cell).
        int gx = Math.floorDiv(wx, CHAMBER_CELL);
        int gz = Math.floorDiv(wz, CHAMBER_CELL);
        double[] tmp = new double[9 * 6];
        int n = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                long hash = 2654435761L * (gx + dx) + 40503L * (gz + dz);
                hash = hash * (hash * hash * 15731 + 789221) + 1376312589L;
                if (((hash >>> 32) & 0xFF) / 255.0 > 0.18) continue; // ~1 in 5 cells
                int cx = (gx + dx) * CHAMBER_CELL + 8 + (int) ((hash >>> 8) & 31);
                int cz = (gz + dz) * CHAMBER_CELL + 8 + (int) ((hash >>> 16) & 31);
                int cy = 15 + (int) ((hash >>> 24) & 31);            // 15..46
                int rx = 6 + (int) ((hash >>> 40) & 7);              // 6..13
                int rz = 6 + (int) ((hash >>> 48) & 7);
                int ry = 4 + (int) ((hash >>> 56) & 3);              // 4..7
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
        cc.shaft1 = caveNoise.columnSampler(wx * 0.045, wz * 0.045);
        cc.shaft2 = caveNoise2.columnSampler(wx * 0.045, wz * 0.045);
        return cc;
    }

    /** True if the solid cell (wx, y, wz) should be carved into air, given
     *  the column's precomputed context. Three systems: vertical shafts
     *  (two XZ-stretched 3D fields intersecting, Y-quantized by 2 — the
     *  field moves slowly in Y so alternate rows share one evaluation),
     *  ellipsoid chambers, and ravines. Shaft cores breach the surface on
     *  land as entrances. Never opens bedrock, never breaches under water. */
    boolean isCave(CaveColumn cc, int wx, int y, int wz, int surfaceH) {
        if (y < 6 || y > surfaceH - 1) return false;
        if (y >= cc.ravineFloor) return true;

        if (y > surfaceH - 4) {
            // Near-surface band: only shaft cores, only on land (entrances).
            if (surfaceH <= SEA_LEVEL + 2) return false;
            double s1 = cc.shaft1.sample((y & ~1) * 0.012);
            double s2 = cc.shaft2.sample((y & ~1) * 0.012);
            return (s1 * s1 + s2 * s2) < 0.0018;
        }

        double[] ch = cc.chambers;
        for (int i = 0; i < ch.length; i += 6) {
            double ex = (wx - ch[i]) * ch[i + 3];
            double ey = (y - ch[i + 1]) * ch[i + 4];
            double ez = (wz - ch[i + 2]) * ch[i + 5];
            if (ex * ex + ey * ey + ez * ez < 1.0) return true;
        }

        double s1 = cc.shaft1.sample((y & ~1) * 0.012);
        double s2 = cc.shaft2.sample((y & ~1) * 0.012);
        return (s1 * s1 + s2 * s2) < 0.0035;
    }

    /** Chamber grid cell size (blocks). One candidate chamber per cell. */
    private static final int CHAMBER_CELL = 48;

    /** Lava level for a carved cell: deep caves flood with lava. */
    boolean isCaveLava(int y) {
        return y >= 6 && y <= LAVA_LEVEL;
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
        if (h < HILLS + 4) return 0;
        if (temperature(wx, wz) < -0.25) return 0;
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
