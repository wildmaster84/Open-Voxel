package net.openvoxel.engine.world;

import net.openvoxel.engine.world.block.BlockType;

import java.util.List;

/**
 * The world's biomes, in priority order: the first biome whose climate
 * window (temperature × humidity × height) contains a column wins, so
 * specific biomes (peaks) come before broad ones (plains). The biome
 * marked default is the catch-all for columns nothing claims.
 *
 * Water is part of the same system: height-window biomes (deep ocean,
 * ocean, beach) come first, so coastlines are just biome borders and the
 * ocean floor, shore, and inland transition as one chain. Climate biomes
 * only apply above the beach line.
 *
 * Add a biome by adding one line to {@link #BIOMES}:
 *
 * <pre>
 * new Biome("savanna", 0.2, 2, 0.0, 2, 1, Chunk.HEIGHT - 1,
 *           BlockType.GRASS, BlockType.DIRT, false),
 * </pre>
 */
public final class BiomeRegistry {

    private static final int SEA = TerrainGenerator.SEA_LEVEL;

    private static final List<Biome> BIOMES = List.of(
            // --- water: height windows, any climate ---
            new Biome("deep_ocean", -2, 2, -2, 2, 1, SEA - 20,
                    BlockType.GRAVEL, BlockType.GRAVEL, false),
            new Biome("ocean", -2, 2, -2, 2, SEA - 19, SEA - 1,
                    BlockType.SAND, BlockType.SAND, false),
            new Biome("beach", -2, 2, -2, 2, SEA, SEA + 3,
                    BlockType.SAND, BlockType.SAND, false),
            // --- land: climate windows ---
            // Peaks: any climate, above the snow line.
            new Biome("snowy_peaks", -2, 2, -2, 2, 200, Chunk.HEIGHT - 1,
                    BlockType.SNOWY_GRASS, BlockType.DIRT, false),
            // Cold regions.
            new Biome("snowy", -2, -0.25, -2, 2, 1, Chunk.HEIGHT - 1,
                    BlockType.SNOWY_GRASS, BlockType.DIRT, false),
            // Hot AND dry.
            new Biome("desert", 0.2, 2, -2, 0.0, 1, Chunk.HEIGHT - 1,
                    BlockType.SAND, BlockType.SAND, false),
            // Everything else.
            new Biome("plains", -2, 2, -2, 2, 1, Chunk.HEIGHT - 1,
                    BlockType.GRASS, BlockType.DIRT, true)
    );

    private static final Biome DEFAULT = BIOMES.stream()
            .filter(b -> b.isDefault).findFirst()
            .orElse(BIOMES.get(BIOMES.size() - 1));

    private BiomeRegistry() {}

    /** First biome whose climate window contains the column; else the default. */
    public static Biome select(double temp, double humidity, int y) {
        for (Biome b : BIOMES)
            if (b.matches(temp, humidity, y)) return b;
        return DEFAULT;
    }

    public static List<Biome> all() { return BIOMES; }
}
