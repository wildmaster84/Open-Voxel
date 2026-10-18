package net.openvoxel.engine.world.block;

/**
 * Directional slab state model: one SLAB block, kind field encodes
 * bottom/top/double/vertical-N/S/E/W. Merging is complement-based.
 */
public class SlabKindTest {

    public static void main(String[] args) {
        long base = BlockState.make(BlockType.SLAB.getId());

        // kind round-trip: all 7 kinds survive encode+decode
        int[] kinds = {
            BlockState.SLAB_KIND_BOTTOM, BlockState.SLAB_KIND_TOP, BlockState.SLAB_KIND_DOUBLE,
            BlockState.SLAB_KIND_VERTICAL_NORTH, BlockState.SLAB_KIND_VERTICAL_SOUTH,
            BlockState.SLAB_KIND_VERTICAL_EAST, BlockState.SLAB_KIND_VERTICAL_WEST
        };
        for (int k : kinds) {
            long s = BlockState.asSlab(base, k);
            check("kind " + k + " round-trips", BlockState.slabKind(s) == k);
            check("kind " + k + " keeps type", BlockState.typeId(s) == BlockType.SLAB.getId());
        }

        // complements
        check("bottom<->top", BlockState.slabComplement(BlockState.SLAB_KIND_BOTTOM) == BlockState.SLAB_KIND_TOP
                && BlockState.slabComplement(BlockState.SLAB_KIND_TOP) == BlockState.SLAB_KIND_BOTTOM);
        check("vertN<->vertS", BlockState.slabComplement(BlockState.SLAB_KIND_VERTICAL_NORTH) == BlockState.SLAB_KIND_VERTICAL_SOUTH
                && BlockState.slabComplement(BlockState.SLAB_KIND_VERTICAL_SOUTH) == BlockState.SLAB_KIND_VERTICAL_NORTH);
        check("vertE<->vertW", BlockState.slabComplement(BlockState.SLAB_KIND_VERTICAL_EAST) == BlockState.SLAB_KIND_VERTICAL_WEST
                && BlockState.slabComplement(BlockState.SLAB_KIND_VERTICAL_WEST) == BlockState.SLAB_KIND_VERTICAL_EAST);
        check("double has no complement", BlockState.slabComplement(BlockState.SLAB_KIND_DOUBLE) == -1);

        // geometry: every kind resolves to a non-empty quad set
        for (int k : kinds) {
            long s = BlockState.asSlab(base, k);
            float[][] quads = BlockShape.SLAB.quads(s);
            check("kind " + k + " has quads", quads != null && quads.length > 0);
            java.util.List<?> boxes = BlockShape.SLAB.collisionBoxes(s);
            check("kind " + k + " has collision", boxes != null && !boxes.isEmpty());
        }

        // occludes: only the double slab occludes
        for (int k : kinds) {
            boolean want = (k == BlockState.SLAB_KIND_DOUBLE);
            check("kind " + k + " occludes=" + want,
                    BlockShape.SLAB.occludes(BlockState.asSlab(base, k)) == want);
        }

        System.out.println("SlabKindTest: all checks passed");
    }

    static void check(String name, boolean ok) {
        if (!ok) { System.out.println("FAIL: " + name); System.exit(1); }
    }
}