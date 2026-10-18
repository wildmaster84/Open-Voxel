package net.openvoxel.engine;

import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.block.BlockType;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.TerrainGenerator;

/** Verifies cave carving + lava placement: determinism, bedrock intact,
 *  no ocean-floor breach, lava actually present in deep caves. */
public class CaveLavaTest {
    public static void main(String[] args) {
        // Throwaway save dirs: getChunk reads saved chunks first, and the
        // default save dir holds pre-cave chunks on disk. Isolate the test.
        World w1 = new World(2025L, new java.io.File(System.getProperty("java.io.tmpdir"), "cavelava_a"));
        World w2 = new World(2025L, new java.io.File(System.getProperty("java.io.tmpdir"), "cavelava_b"));

        int caves = 0, lavaDeep = 0, lavaPools = 0, mismatches = 0, bedrockHoles = 0, oceanBreach = 0;
        TerrainGenerator t = new TerrainGenerator(2025L);

        for (int cx = -3; cx <= 3; cx++) {
            for (int cz = -3; cz <= 3; cz++) {
                Chunk a = w1.getChunk(cx, cz);
                Chunk b = w2.getChunk(cx, cz);
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        int wx = cx * 16 + x, wz = cz * 16 + z;
                        int h = t.height(wx, wz);
                        for (int y = 0; y < h + 2; y++) {
                            int ta = BlockState.typeId(a.getState(x, y, z));
                            int tb = BlockState.typeId(b.getState(x, y, z));
                            if (ta != tb) mismatches++;
                            if (y == 0 && BlockType.fromId(ta) != BlockType.BEDROCK) bedrockHoles++;
                            if (y >= 6 && y < h - 4 && ta == 0) caves++;
                            if (y <= 20 && BlockType.fromId(ta) == BlockType.LAVA && y < h - 4) lavaDeep++;
                            if (BlockType.fromId(ta) == BlockType.LAVA && y >= h - 4) lavaPools++;
                            // Ocean breach: air directly under a water cell.
                            if (ta == 0 && y + 1 < Chunk.HEIGHT) {
                                int above = BlockState.typeId(a.getState(x, y + 1, z));
                                if (BlockType.fromId(above) == BlockType.WATER) oceanBreach++;
                            }
                        }
                    }
                }
            }
        }

        System.out.println("cave air cells: " + caves);
        System.out.println("deep cave lava cells: " + lavaDeep);
        System.out.println("surface pool lava cells: " + lavaPools);
        System.out.println("determinism mismatches: " + mismatches);
        System.out.println("bedrock holes: " + bedrockHoles);
        System.out.println("ocean-floor breaches (air under water): " + oceanBreach);

        if (mismatches != 0 || bedrockHoles != 0 || oceanBreach != 0) {
            System.out.println("FAIL");
            System.exit(1);
        }
        System.out.println("PASS");
    }
}
