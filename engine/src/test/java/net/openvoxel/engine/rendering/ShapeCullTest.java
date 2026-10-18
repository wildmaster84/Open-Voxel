package net.openvoxel.engine.rendering;

import net.openvoxel.engine.world.block.BlockShape;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

import java.lang.reflect.Method;

/**
 * Locks in two mesher behaviors:
 *  1. Shape quads are culled by GEOMETRY (boundary plane), not quad index —
 *     interior quads (slab mid face, door inner panel face) must come back
 *     -1 from faceForQuad so a solid neighbor cell never culls them.
 *  2. Log axis: end-grain texture on the two axis faces, bark elsewhere.
 */
public final class ShapeCullTest {

    public static void main(String[] args) throws Exception {
        Method ffq = ChunkMesher.class.getDeclaredMethod("faceForQuad", float[].class);
        ffq.setAccessible(true);

        // --- slab: bottom slab's top face is interior (y=0.5) -> never culled;
        //     its bottom face (y=0) and side faces are cullable. ---
        float[][] bottomSlab = BlockShape.SLAB.quads(
                BlockState.asSlab(BlockState.make(BlockType.SLAB.getId()), BlockState.SLAB_KIND_BOTTOM));
        check("bottom slab top face interior", (int) ffq.invoke(null, bottomSlab[0]) == -1);
        check("bottom slab bottom on boundary", (int) ffq.invoke(null, bottomSlab[1]) == 1);
        check("bottom slab -Z side on boundary", (int) ffq.invoke(null, bottomSlab[4]) == 4);

        float[][] topSlab = BlockShape.SLAB.quads(
                BlockState.asSlab(BlockState.make(BlockType.SLAB.getId()), BlockState.SLAB_KIND_TOP));
        check("top slab top on boundary", (int) ffq.invoke(null, topSlab[0]) == 0);
        check("top slab bottom interior", (int) ffq.invoke(null, topSlab[1]) == -1);

        // --- door: closed facing S (panel z 1-T..1): +Z face on boundary,
        //     -Z face interior; both must classify accordingly. ---
        float[][] door = BlockShape.DOOR.quads(
                BlockState.asDoor(BlockState.make(BlockType.DOOR.getId()), 1, false, false));
        check("door outer +Z on boundary", (int) ffq.invoke(null, door[5]) == 5);
        check("door inner -Z interior", (int) ffq.invoke(null, door[4]) == -1);

        // --- log axis: state round-trip + end-grain faces ---
        long up = BlockState.withAxis(BlockState.make(BlockType.OAK_LOG.getId()), BlockState.AXIS_Y);
        long sx = BlockState.withAxis(BlockState.make(BlockType.OAK_LOG.getId()), BlockState.AXIS_X);
        long sz = BlockState.withAxis(BlockState.make(BlockType.OAK_LOG.getId()), BlockState.AXIS_Z);
        check("axis round-trip", BlockState.logAxis(sx) == BlockState.AXIS_X);
        BlockType log = BlockType.OAK_LOG;
        check("Y axis: end-grain top+bottom",
                log.getTextureForFace(0, up) == log.top && log.getTextureForFace(1, up) == log.top);
        check("Y axis: bark sides", log.getTextureForFace(2, up) == log.left
                && log.getTextureForFace(4, up) == log.left);
        check("X axis: end-grain ±X",
                log.getTextureForFace(2, sx) == log.top && log.getTextureForFace(3, sx) == log.top);
        check("X axis: bark top", log.getTextureForFace(0, sx) == log.left);
        check("Z axis: end-grain ±Z",
                log.getTextureForFace(4, sz) == log.top && log.getTextureForFace(5, sz) == log.top);
        check("Z axis: bark +X", log.getTextureForFace(3, sz) == log.left);

        System.out.println("ShapeCullTest: all checks passed");
    }

    private static void check(String name, boolean ok) {
        if (!ok) {
            System.out.println("FAIL: " + name);
            System.exit(1);
        }
    }
}
