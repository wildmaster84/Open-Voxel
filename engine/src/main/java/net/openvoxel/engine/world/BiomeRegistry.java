package net.openvoxel.engine.world;

import net.openvoxel.engine.world.block.BlockRegistry;

import java.util.List;
import net.openvoxel.engine.world.block.Block;

public final class BiomeRegistry {

    private static final int SEA = TerrainGenerator.SEA_LEVEL;

    public static final double SNOW_TEMP = -0.25;
    public static final double DESERT_TEMP = 0.20;
    public static final double DESERT_HUMIDITY = 0.0;

    public static final double BLEND = 0.010;

    public static final double HILLS_AT = 0.5;

    public static final int PEAK_Y = 200;

    public static final int BEACH_TOP = SEA + 3;

    public static final Biome DEEP_OCEAN = new Biome("deep_ocean", -2, 2, -2, 2,
            1, SEA - 20, BlockRegistry.GRAVEL, BlockRegistry.GRAVEL, false);
    public static final Biome OCEAN = new Biome("ocean", -2, 2, -2, 2,
            SEA - 19, SEA - 1, BlockRegistry.SAND, BlockRegistry.SAND, false);
    public static final Biome BEACH = new Biome("beach", -2, 2, -2, 2,
            SEA, BEACH_TOP, BlockRegistry.SAND, BlockRegistry.SAND, false);
    public static final Biome SNOWY_BEACH = new Biome("snowy_beach", -2, 2, -2, 2,
            SEA, BEACH_TOP, BlockRegistry.SNOW, BlockRegistry.SAND, false);
    public static final Biome SNOWY_PEAKS = new Biome("snowy_peaks", -2, 2, -2, 2,
            PEAK_Y, Chunk.HEIGHT - 1, BlockRegistry.SNOW, BlockRegistry.DIRT, false);

    public static final Biome SNOWY = new Biome("snowy", -2, SNOW_TEMP, -2, 2,
            1, Chunk.HEIGHT - 1, BlockRegistry.SNOWY_GRASS, BlockRegistry.DIRT, false);
    public static final Biome SNOWY_HILLS = new Biome("snowy_hills", -2, SNOW_TEMP, -2, 2,
            1, Chunk.HEIGHT - 1, BlockRegistry.SNOWY_GRASS, BlockRegistry.DIRT, false, true);

    public static final Biome DESERT = new Biome("desert", DESERT_TEMP, 2, -2, DESERT_HUMIDITY,
            1, Chunk.HEIGHT - 1, BlockRegistry.SAND, BlockRegistry.SAND, false);
    public static final Biome DESERT_HILLS = new Biome("desert_hills", DESERT_TEMP, 2, -2, DESERT_HUMIDITY,
            1, Chunk.HEIGHT - 1, BlockRegistry.SAND, BlockRegistry.SAND, false, true);

    public static final Biome PLAINS = new Biome("plains", -2, 2, -2, 2,
            1, Chunk.HEIGHT - 1, BlockRegistry.GRASS, BlockRegistry.DIRT, true);
    public static final Biome PLAINS_HILLS = new Biome("plains_hills", -2, 2, -2, 2,
            1, Chunk.HEIGHT - 1, BlockRegistry.GRASS, BlockRegistry.DIRT, false, true);

    private static final List<Biome> BIOMES = List.of(
            DEEP_OCEAN, OCEAN, BEACH, SNOWY_BEACH, SNOWY_PEAKS,
            SNOWY, SNOWY_HILLS, DESERT, DESERT_HILLS, PLAINS, PLAINS_HILLS);

    private BiomeRegistry() {}

    public static final class Climate {
        public final double snowy, desert, plains;
        Climate(double snowy, double desert, double plains) {
            this.snowy = snowy; this.desert = desert; this.plains = plains;
        }
        public Biome dominant() {
            if (snowy >= desert && snowy >= plains) return SNOWY;
            if (desert >= plains) return DESERT;
            return PLAINS;
        }
    }

    public static Climate climate(double temp, double humidity) {
        double wSnowy = 1.0 - smoothstep(SNOW_TEMP - BLEND, SNOW_TEMP + BLEND, temp);
        double wDesert = smoothstep(DESERT_TEMP - BLEND, DESERT_TEMP + BLEND, temp)
                * (1.0 - smoothstep(DESERT_HUMIDITY - BLEND, DESERT_HUMIDITY + BLEND, humidity));
        double wPlains = 1.0 - wSnowy - wDesert;
        if (wPlains < 0) wPlains = 0;
        double sum = wSnowy + wDesert + wPlains;
        return new Climate(wSnowy / sum, wDesert / sum, wPlains / sum);
    }

    public static Biome hilly(Biome b) {
        if (b == SNOWY) return SNOWY_HILLS;
        if (b == DESERT) return DESERT_HILLS;
        if (b == PLAINS) return PLAINS_HILLS;
        return b;
    }

    public static Biome select(double temp, double humidity, int y, double hilliness, int beachTop) {
        if (y <= SEA - 20) return DEEP_OCEAN;
        if (y <= SEA - 1) return OCEAN;
        if (y <= beachTop) return temp < SNOW_TEMP ? SNOWY_BEACH : BEACH;
        if (y >= PEAK_Y) return SNOWY_PEAKS;
        Biome base = climate(temp, humidity).dominant();
        return hilliness >= HILLS_AT ? hilly(base) : base;
    }

    public static Biome select(double temp, double humidity, int y, double hilliness) {
        return select(temp, humidity, y, hilliness, BEACH_TOP);
    }

    public static Biome select(double temp, double humidity, int y) {
        return select(temp, humidity, y, 0);
    }

    public static List<Biome> all() { return BIOMES; }

    private static double smoothstep(double e0, double e1, double x) {
        double t = (x - e0) / (e1 - e0);
        if (t < 0) t = 0; else if (t > 1) t = 1;
        return t * t * (3 - 2 * t);
    }
}
