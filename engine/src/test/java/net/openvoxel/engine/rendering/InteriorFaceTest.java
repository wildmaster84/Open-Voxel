package net.openvoxel.engine.rendering;

import net.openvoxel.engine.world.block.BlockShape;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

/**
 * Interior-quad face classification: partial-block faces that sit at
 * mid-block (slab undersides, stair risers) must be lit/shaded like the
 * face they point toward, not pulled from the block's own sky-flooded
 * cell at shade 1.0. Regression test for the "bright undersides" bug.
 */
public class InteriorFaceTest {

    public static void main(String[] args) {
        // Top slab: its bottom face (at y=0.5) is interior and must
        // classify as BOTTOM (1). Its top face is on the boundary already.
        long topSlab = BlockState.asSlab(BlockState.make(BlockType.SLAB.getId()),
                BlockState.SLAB_KIND_TOP);
        float[] topSlabBottom = findQuad(BlockShape.SLAB.quads(topSlab), 0.5f, 1);
        check("top slab underside exists", topSlabBottom != null);
        check("top slab underside -> BOTTOM",
                invokeInteriorFace(topSlabBottom, topSlab) == 1);

        // Bottom slab: its top face (at y=0.5) is interior -> TOP (0).
        long botSlab = BlockState.asSlab(BlockState.make(BlockType.SLAB.getId()),
                BlockState.SLAB_KIND_BOTTOM);
        float[] botSlabTop = findQuad(BlockShape.SLAB.quads(botSlab), 0.5f, 1);
        check("bottom slab top exists", botSlabTop != null);
        check("bottom slab top -> TOP",
                invokeInteriorFace(botSlabTop, botSlab) == 0);

        // Vertical west slab (solid x=0..0.5): its inner face at x=0.5
        // must point RIGHT (+X = 3) into the empty half.
        long westSlab = BlockState.asSlab(BlockState.make(BlockType.SLAB.getId()),
                BlockState.SLAB_KIND_VERTICAL_WEST);
        float[] westInner = findQuad(BlockShape.SLAB.quads(westSlab), 0.5f, 0);
        check("vertical west inner face exists", westInner != null);
        check("vertical west inner -> RIGHT",
                invokeInteriorFace(westInner, westSlab) == 3);

        // Stairs (facing NORTH=0, right side up): the step riser at y=0.5
        // must classify as a horizontal face (TOP=0 or BOTTOM=1), never -1.
        long stairs = BlockState.asStairs(BlockState.make(BlockType.STAIR.getId()), 0, false);
        for (float[] q : BlockShape.STAIRS.quads(stairs)) {
            int f = invokeInteriorFace(q, stairs);
            check("stair quad classifies (" + f + ")", f >= 0 && f < 6);
        }

        System.out.println("InteriorFaceTest: all checks passed");
    }

    /** Finds a quad whose verts all share the given constant coordinate. */
    static float[] findQuad(float[][] quads, float value, int axis) {
        for (float[] q : quads) {
            boolean all = true;
            for (int v = 0; v < 6 && all; v++) {
                if (q[v * 5 + axis] != value) all = false;
            }
            if (all) return q;
        }
        return null;
    }

    static int invokeInteriorFace(float[] verts, long state) {
        try {
            java.lang.reflect.Method m = ChunkMesher.class.getDeclaredMethod(
                    "interiorFace", float[].class, BlockType.class, long.class);
            m.setAccessible(true);
            return (int) m.invoke(null, verts, BlockType.fromId(BlockState.typeId(state)), state);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static void check(String name, boolean ok) {
        if (!ok) { System.out.println("FAIL: " + name); System.exit(1); }
    }
}