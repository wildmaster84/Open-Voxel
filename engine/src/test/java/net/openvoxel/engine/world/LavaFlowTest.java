package net.openvoxel.engine.world;

import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

/** Headless lava flow test: does lava spread with range 3 and slow delay? */
public class LavaFlowTest {
    public static void main(String[] a) throws Exception {
        World w = new World(7L, new java.io.File(System.getProperty("java.io.tmpdir"), "lavaflow_" + System.nanoTime()));
        final java.util.List<int[]> changed = new java.util.concurrent.CopyOnWriteArrayList<>();
        LiquidSimulator sim = new LiquidSimulator(w, (x, y, z) -> changed.add(new int[]{x, y, z}));

        // Flat stone floor at y=63, carved air room at y=64 (natural terrain
        // interferes otherwise), source lava at origin.
        for (int x = -6; x <= 6; x++) for (int z = -6; z <= 6; z++) {
            w.setBlock(x, 63, z, new net.openvoxel.engine.world.AbstractBlock(BlockType.STONE.getId()));
            w.setBlock(x, 64, z, new net.openvoxel.engine.world.AbstractBlock(BlockType.AIR.getId()));
            w.setBlock(x, 65, z, new net.openvoxel.engine.world.AbstractBlock(BlockType.AIR.getId()));
        }
        w.setBlock(0, 64, 0, new net.openvoxel.engine.world.AbstractBlock(BlockType.LAVA.getId()));
        sim.scheduleAround(0, 64, 0); // server calls this after every edit

        // 400 sim ticks (20 s) - lava delay is 30 ticks, so plenty.
        for (int i = 0; i < 400; i++) sim.tick();
        System.out.println("sim changes: " + changed.size());

        int lava = 0, maxRange = 0;
        for (int x = -6; x <= 6; x++) for (int z = -6; z <= 6; z++) {
            long s = w.getState(x, 64, z);
            if (BlockType.fromId(BlockState.typeId(s)) == BlockType.LAVA) {
                lava++;
                int d = Math.max(Math.abs(x), Math.abs(z));
                if (d > maxRange) maxRange = d;
            }
        }
        System.out.println("lava cells: " + lava + ", max chebyshev range: " + maxRange);
        if (lava < 5 || maxRange > 3) { System.out.println("FAIL"); System.exit(1); }
        System.out.println("PASS (lava spreads, range <= 3)");
    }
}
