package net.openvoxel.engine.world.block;

import net.openvoxel.engine.world.block.BlockPlacement.PlacementContext;
import net.openvoxel.engine.world.block.BlockPlacement.BlockEditSink;
import net.openvoxel.engine.world.block.BlockPlacement.ReplacePolicy;

/** Verifies the placement screening rules: replace policy, footing
 *  whitelist, and slab merge geometry. */
public class PlacementRulesTest {
    static int pass = 0, fail = 0;
    static void check(boolean ok, String what) {
        if (ok) { pass++; System.out.println("  PASS " + what); }
        else    { fail++; System.out.println("  FAIL " + what); }
    }

    /** Flat world sink: stone floor at y=0, everything else air. */
    static BlockEditSink flatWorld() {
        return new BlockEditSink() {
            @Override public long getStateAt(int x, int y, int z) {
                if (y == 0) return BlockState.make(BlockType.STONE.getId());
                return BlockState.make(BlockType.AIR.getId());
            }
            @Override public void setBlock(int x, int y, int z, long state) {}
        };
    }
    /** World with a dirt block at (0,1,0). */
    static BlockEditSink dirtWorld() {
        return new BlockEditSink() {
            @Override public long getStateAt(int x, int y, int z) {
                if (y == 0) return BlockState.make(BlockType.STONE.getId());
                if (x == 0 && y == 1 && z == 0) return BlockState.make(BlockType.DIRT.getId());
                return BlockState.make(BlockType.AIR.getId());
            }
            @Override public void setBlock(int x, int y, int z, long state) {}
        };
    }
    /** World with water at (0,2,0). */
    static BlockEditSink waterWorld() {
        return new BlockEditSink() {
            @Override public long getStateAt(int x, int y, int z) {
                if (y == 0) return BlockState.make(BlockType.STONE.getId());
                if (x == 0 && y == 2 && z == 0) return BlockState.asWater(BlockState.make(BlockType.WATER.getId()), 0, false);
                return BlockState.make(BlockType.AIR.getId());
            }
            @Override public void setBlock(int x, int y, int z, long state) {}
        };
    }

    public static void main(String[] args) {
        System.out.println("PlacementRulesTest:");

        // --- replace policy ---
        check(BlockPlacement.replacePolicy(BlockType.STONE) == ReplacePolicy.REPLACEABLE,
                "stone replaces non-solid content");
        check(BlockPlacement.replacePolicy(BlockType.WATER) == ReplacePolicy.NOTHING,
                "water never overwrites");
        check(BlockPlacement.replacePolicy(BlockType.LAVA) == ReplacePolicy.NOTHING,
                "lava never overwrites");

        // --- canReplaceInto ---
        check(BlockPlacement.canReplaceInto(BlockType.STONE, BlockType.AIR,
                BlockState.make(BlockType.AIR.getId())), "into air always ok");
        check(BlockPlacement.canReplaceInto(BlockType.STONE, BlockType.WATER,
                BlockState.asWater(BlockState.make(BlockType.WATER.getId()), 0, false)),
                "stone into water ok");
        check(BlockPlacement.canReplaceInto(BlockType.STONE, BlockType.STONE,
                BlockState.make(BlockType.STONE.getId())) == false, "stone into stone rejected");
        check(BlockPlacement.canReplaceInto(BlockType.WATER, BlockType.STONE,
                BlockState.make(BlockType.STONE.getId())) == false, "water into stone rejected");
        check(BlockPlacement.canReplaceInto(BlockType.WATER, BlockType.AIR,
                BlockState.make(BlockType.AIR.getId())), "water into air ok");
        check(BlockPlacement.canReplaceInto(BlockType.STONE, BlockType.FLOWER,
                BlockState.make(BlockType.FLOWER.getId())), "stone replaces flower");
        long slabBottom = BlockState.asSlab(BlockState.make(BlockType.SLAB.getId()),
                BlockState.SLAB_KIND_BOTTOM);
        check(BlockPlacement.canReplaceInto(BlockType.STONE, BlockType.SLAB, slabBottom),
                "placing into partial slab cell allowed (legacy path)");
        long slabDouble = BlockState.asSlab(BlockState.make(BlockType.SLAB.getId()),
                BlockState.SLAB_KIND_DOUBLE);
        check(BlockPlacement.canReplaceInto(BlockType.STONE, BlockType.SLAB, slabDouble) == false,
                "double slab is solid");

        // --- footing whitelist ---
        BlockEditSink dirt = dirtWorld();
        check(BlockPlacement.footingOk(BlockType.FLOWER, dirt, 0, 2, 0),
                "flower on dirt ok");
        check(BlockPlacement.footingOk(BlockType.FLOWER, flatWorld(), 5, 2, 5) == false,
                "flower on stone rejected");
        check(BlockPlacement.footingOk(BlockType.STONE, flatWorld(), 5, 2, 5),
                "stone has no footing restriction");
        check(BlockPlacement.footingOk(BlockType.TALLGRASS, dirt, 0, 2, 0),
                "tall grass on dirt ok");

        // --- slab merge via clicked-cell path (the in-world geometry) ---
        // Bottom slab at (0,1,0); click its TOP face with another slab:
        // normal +Y, hit fy=0.9 (inside the slab cell). The merge must
        // accept because fy > 0.5 counts as the empty (upper) half.
        PlacementContext clickTop = new PlacementContext(0, 1, 0, 0.5f, 0.9f, 0.5f, 0);
        long existing = BlockState.asSlab(BlockState.make(BlockType.SLAB.getId()),
                BlockState.SLAB_KIND_BOTTOM);
        long merged = BlockType.SLAB.placeIntoExisting(dirt, 0, 1, 0, existing, clickTop);
        check(merged != -1 && BlockState.slabKind(merged) == BlockState.SLAB_KIND_DOUBLE,
                "click slab top face merges to double");
        // Click the slab's SIDE (normal +X, hit inside lower half fy=0.2):
        PlacementContext clickSideLow = new PlacementContext(1, 0, 0, 0.2f, 0.2f, 0.5f, 0);
        check(BlockType.SLAB.placeIntoExisting(dirt, 0, 1, 0, existing, clickSideLow) == -1,
                "click slab side low half rejected");

        System.out.println("PlacementRulesTest: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
