package net.openvoxel.engine;

import net.openvoxel.engine.world.TerrainGenerator;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.block.BlockType;
import net.openvoxel.engine.world.block.BlockState;
import static net.openvoxel.engine.world.TerrainGenerator.SEA_LEVEL;

/** Headless terrain generator verification (no GL). */
public class TerrainGenTest {
    private static final int SEA = SEA_LEVEL;
    public static void main(String[] args) {
        long seed = 2025L;
        TerrainGenerator g = new TerrainGenerator(seed);

        // 1. Determinism: same seed -> identical chunk bytes.
        World w1 = new World(seed);
        World w2 = new World(seed);
        Chunk c1 = w1.getChunk(0, 0);
        Chunk c2 = w2.getChunk(0, 0);
        int mismatches = 0;
        for (int x = 0; x < 16; x++)
            for (int z = 0; z < 16; z++)
                for (int y = 0; y < Chunk.HEIGHT; y++)
                    if (c1.getState(x, y, z) != c2.getState(x, y, z)) mismatches++;
        System.out.println("determinism mismatches: " + mismatches);

        // 2. Height distribution over a 512x512 area.
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        long sum = 0; int n = 0;
        int ocean = 0, beach = 0, plains = 0, hills = 0, mountains = 0, peaks = 0;
        for (int x = -3000; x < 3000; x += 8) {
            for (int z = -3000; z < 3000; z += 8) {
                int h = g.height(x, z);
                min = Math.min(min, h); max = Math.max(max, h);
                sum += h; n++;
                if (h < 88) ocean++;
                else if (h <= 93) beach++;
                else if (h <= 110) plains++;
                else if (h <= 150) hills++;
                else if (h <= 200) mountains++;
                else peaks++;
            }
        }
        System.out.printf("height min/max/avg: %d / %d / %.1f%n", min, max, (double) sum / n);
        System.out.printf("ocean %d  beach %d  plains %d  hills %d  mountains %d  peaks %d%n",
                ocean, beach, plains, hills, mountains, peaks);

        // 2b. Histogram (10-block buckets) — where the landmass actually sits.
        int[] buckets = new int[26];
        for (int x = -3000; x < 3000; x += 8) {
            for (int z = -3000; z < 3000; z += 8) {
                int b = g.height(x, z) / 10;
                if (b >= 0 && b < buckets.length) buckets[b]++;
            }
        }
        for (int b = 0; b < buckets.length; b++) {
            if (buckets[b] == 0) continue;
            System.out.printf("h %3d-%3d: %s %d%n", b * 10, b * 10 + 9,
                    new String(new char[Math.min(60, buckets[b] / 800)]).replace('\0', '#'),
                    buckets[b]);
        }

        // 3. Trees: count in a few chunks + verify they only stand on grass.
        int treeTotal = 0;
        for (int cx = -6; cx <= 6; cx += 2) {
            Chunk c = w1.getChunk(cx, -6);
            for (int x = 0; x < 16; x++)
                for (int z = 0; z < 16; z++)
                    for (int y = 1; y < Chunk.HEIGHT; y++)
                        if (c.getState(x, y, z) == BlockType.OAK_LOG.getId()) {
                            treeTotal++;
                            // Trunk base must sit on grass/snowy grass.
                            long below = c.getState(x, y - 1, z);
                            if (below != BlockType.GRASS.getId() && below != BlockType.SNOWY_GRASS.getId()) {
                                System.out.println("BAD TREE at chunk " + cx + " " + x + "," + y + "," + z
+ " below=" + BlockType.fromId(BlockState.typeId(below)));
                            }
                            break; // count trunks at base only (first log from bottom)
                        }
        }
        System.out.println("trees in 8 chunks: " + treeTotal);

        // 4. ASCII map: 80x50 view of surface heights at 8-block resolution.
        char[] ramp = {'~', '.', ':', '-', '=', '+', '*', '#', '@'};
        // Find the tallest sampled point, then map around it.
        int bx = 0, bz = 0, bh = 0;
        for (int x = -3000; x < 3000; x += 8)
            for (int z = -3000; z < 3000; z += 8) {
                int h = g.height(x, z);
                if (h > bh) { bh = h; bx = x; bz = z; }
            }
        System.out.println("tallest: " + bh + " at " + bx + "," + bz);

        // 5. Shore transect: find a coastline, print heights crossing it.
        //    A good beach descends gradually: no 2+ block steps to water.
        outer:
        for (int x = -3000; x < 3000; x += 16) {
            for (int z = -3000; z < 3000; z += 16) {
                if (g.height(x, z) > SEA && g.height(x + 64, z) < SEA - 4) {
                    System.out.println("shore transect at " + x + "," + z + ":");
                    StringBuilder sb = new StringBuilder();
                    for (int i = -8; i <= 40; i++) {
                        sb.append(g.height(x + i * 4, z)).append(' ');
                    }
                    System.out.println(sb);
                    break outer;
                }
            }
        }

        for (int zr = 0; zr < 50; zr++) {
            StringBuilder sb = new StringBuilder();
            for (int xr = 0; xr < 80; xr++) {
                int h = g.height(bx + (xr - 40) * 8, bz + (zr - 25) * 8);
                int idx = (int) ((h - 40) / 200.0 * (ramp.length - 1));
                idx = Math.max(0, Math.min(ramp.length - 1, idx));
                sb.append(h <= 92 ? '~' : ramp[idx]);
            }
            System.out.println(sb);
        }
    }
}
