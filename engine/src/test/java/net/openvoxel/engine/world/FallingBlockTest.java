package net.openvoxel.engine.world;

import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

/** Headless falling-block test: sand drops onto ground, through water,
 *  stacks on fallen sand, and stays put when supported. */
public class FallingBlockTest {
    static int pass = 0, fail = 0;
    static void check(boolean ok, String what) {
        if (ok) { pass++; System.out.println("  PASS " + what); }
        else    { fail++; System.out.println("  FAIL " + what); }
    }


    /** Drains pending falls and applies them instantly (headless: no entity animation). */
    static void applyPending(FallingBlockSimulator sim, World w) {
        java.util.List<FallingBlockSimulator.PendingFall> falls;
        while ((falls = sim.drainPending()) != null) {
            for (FallingBlockSimulator.PendingFall f : falls) {
                w.setBlock(f.x, f.y, f.z, new AbstractBlock(BlockState.make(BlockType.AIR.getId())));
                w.setBlock(f.x, f.landY, f.z, new AbstractBlock(f.state));
                sim.scheduleAround(f.x, f.y, f.z);
                sim.scheduleAround(f.x, f.landY, f.z);
            }
        }
    }
    public static void main(String[] a) throws Exception {
        World w = new World(7L, new java.io.File(System.getProperty("java.io.tmpdir"), "fallblock_" + System.nanoTime()));
        final java.util.List<int[]> changed = new java.util.concurrent.CopyOnWriteArrayList<>();
        FallingBlockSimulator sim = new FallingBlockSimulator(w, (x, y, z) -> changed.add(new int[]{x, y, z}));

        // Flat stone floor at y=63, air room y=64..70.
        for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) {
            w.setBlock(x, 63, z, new AbstractBlock(BlockType.STONE.getId()));
            for (int y = 64; y <= 70; y++) w.setBlock(x, y, z, new AbstractBlock(BlockType.AIR.getId()));
        }

        // 1. Sand placed mid-air falls to the floor (y=65 -> y=64).
        w.setBlock(0, 65, 0, new AbstractBlock(BlockType.SAND.getId()));
        sim.scheduleAround(0, 65, 0);
        for (int i = 0; i < 20; i++) { sim.tick(); applyPending(sim, w); }
        check(BlockType.fromId(BlockState.typeId(w.getState(0, 64, 0))) == BlockType.SAND
                && BlockType.fromId(BlockState.typeId(w.getState(0, 65, 0))) == BlockType.AIR,
                "sand falls to floor, vacates origin");

        // 2. Sand stays put on solid ground (no infinite re-fall).
        int c1 = changed.size();
        for (int i = 0; i < 10; i++) { sim.tick(); applyPending(sim, w); }
        check(changed.size() == c1, "supported sand stays put");

        // 3. Sand falls through water and lands on the floor; the water
        //    cell it vacated gets refilled by flow (liquid sim would do
        //    that; here we just verify the sand sank through).
        w.setBlock(2, 65, 0, new AbstractBlock(BlockType.WATER.getId()));
        w.setBlock(2, 64, 0, new AbstractBlock(BlockType.WATER.getId()));
        w.setBlock(2, 66, 0, new AbstractBlock(BlockType.SAND.getId()));
        sim.scheduleAround(2, 66, 0);
        for (int i = 0; i < 20; i++) { sim.tick(); applyPending(sim, w); }
        check(BlockType.fromId(BlockState.typeId(w.getState(2, 64, 0))) == BlockType.SAND
                && BlockType.fromId(BlockState.typeId(w.getState(2, 63, 0))) == BlockType.STONE,
                "sand sinks through water, lands on floor");
        check(BlockType.fromId(BlockState.typeId(w.getState(2, 66, 0))) == BlockType.AIR,
                "vacated origin cell cleared");
        check(BlockType.fromId(BlockState.typeId(w.getState(2, 65, 0))) == BlockType.WATER,
                "water cell above landing spot intact");

        // 4. Stacking: sand dropped on sand stacks (two cells, bottom
        //    supported by floor, top supported by sand).
        w.setBlock(-2, 66, 0, new AbstractBlock(BlockType.SAND.getId()));
        w.setBlock(-2, 67, 0, new AbstractBlock(BlockType.SAND.getId()));
        sim.scheduleAround(-2, 66, 0);
        sim.scheduleAround(-2, 67, 0);
        for (int i = 0; i < 20; i++) { sim.tick(); applyPending(sim, w); }
        check(BlockType.fromId(BlockState.typeId(w.getState(-2, 64, 0))) == BlockType.SAND
                && BlockType.fromId(BlockState.typeId(w.getState(-2, 65, 0))) == BlockType.SAND
                && BlockType.fromId(BlockState.typeId(w.getState(-2, 66, 0))) == BlockType.AIR
                && BlockType.fromId(BlockState.typeId(w.getState(-2, 67, 0))) == BlockType.AIR,
                "two sand stack on floor");

        // 5. Support removal: breaking the floor under sand makes it fall.
        //    Simulate a player edit: clear floor cell, schedule around it.
        w.setBlock(0, 63, 0, new AbstractBlock(BlockType.AIR.getId()));
        sim.scheduleAround(0, 63, 0);
        for (int i = 0; i < 20; i++) { sim.tick(); applyPending(sim, w); }
        // Sand at y=64 now has air below (y=63) -> falls to y=63.
        check(BlockType.fromId(BlockState.typeId(w.getState(0, 63, 0))) == BlockType.SAND,
                "sand falls when support broken");

        // 6. Gravel falls too.
        w.setBlock(4, 65, 0, new AbstractBlock(BlockType.GRAVEL.getId()));
        sim.scheduleAround(4, 65, 0);
        for (int i = 0; i < 20; i++) { sim.tick(); applyPending(sim, w); }
        check(BlockType.fromId(BlockState.typeId(w.getState(4, 64, 0))) == BlockType.GRAVEL,
                "gravel falls");

        // 7. Non-falling blocks never move: stone placed mid-air stays.
        w.setBlock(-4, 68, 0, new AbstractBlock(BlockType.STONE.getId()));
        sim.scheduleAround(-4, 68, 0);
        for (int i = 0; i < 10; i++) { sim.tick(); applyPending(sim, w); }
        check(BlockType.fromId(BlockState.typeId(w.getState(-4, 68, 0))) == BlockType.STONE,
                "stone does not fall");
        // 9. Cascade: three stacked sand, break the bottom -> middle AND top fall.
        w.setBlock(4, 64, 0, new AbstractBlock(BlockType.SAND.getId()));
        w.setBlock(4, 65, 0, new AbstractBlock(BlockType.SAND.getId()));
        w.setBlock(4, 66, 0, new AbstractBlock(BlockType.SAND.getId()));
        w.setBlock(4, 64, 0, new AbstractBlock(BlockType.AIR.getId())); // break the bottom
        sim.scheduleAround(4, 64, 0);
        for (int i = 0; i < 40; i++) { sim.tick(); applyPending(sim, w); }
        check(BlockType.fromId(BlockState.typeId(w.getState(4, 64, 0))) == BlockType.SAND
                && BlockType.fromId(BlockState.typeId(w.getState(4, 65, 0))) == BlockType.SAND
                && BlockType.fromId(BlockState.typeId(w.getState(4, 66, 0))) == BlockType.AIR,
                "stacked sand cascades to the floor");

        System.out.println("FallingBlockTest: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
        System.out.println("PASS");
    }
}