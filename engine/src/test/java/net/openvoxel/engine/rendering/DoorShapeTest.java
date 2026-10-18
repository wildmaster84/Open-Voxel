package net.openvoxel.engine.rendering;

import net.openvoxel.engine.physics.PhysicsEngine.AABB;
import net.openvoxel.engine.world.block.BlockShape;
import net.openvoxel.engine.world.block.BlockState;

import java.util.List;

/**
 * Headless check of door state encoding + panel geometry:
 * state bits round-trip, closed panel hugs the facing edge, open panel
 * swings to the CW (left-hinge) edge, lower/upper seam quads are
 * degenerate, UVs give big faces the full texture and edges a slice.
 */
public final class DoorShapeTest {

    private static final int N = 0, S = 1, E = 2, W = 3;
    private static final float T = FaceRenderer.DOOR_T;

    public static void main(String[] args) {
        // --- state encoding round-trip ---
        long s = BlockState.asDoor(BlockState.make(20), S, true, true);
        check("facing round-trip", BlockState.doorFacing(s) == S);
        check("open round-trip", BlockState.doorOpen(s));
        check("upper round-trip", BlockState.doorUpper(s));
        check("type preserved", BlockState.typeId(s) == 20);
        check("withDoorOpen clears", !BlockState.doorOpen(BlockState.withDoorOpen(s, false)));
        check("withDoorOpen keeps bits",
                BlockState.doorFacing(BlockState.withDoorOpen(s, false)) == S
                && BlockState.doorUpper(BlockState.withDoorOpen(s, false)));

        // --- panel edge mapping ---
        check("closed panel on facing edge", FaceRenderer.doorPanelEdge(S, false) == S);
        check("open N->E", FaceRenderer.doorPanelEdge(N, true) == E);
        check("open E->S", FaceRenderer.doorPanelEdge(E, true) == S);
        check("open S->W", FaceRenderer.doorPanelEdge(S, true) == W);
        check("open W->N", FaceRenderer.doorPanelEdge(W, true) == N);

        // --- hinge bit: state round-trip + mirrored swing ---
        long hs = BlockState.asDoor(BlockState.make(20), N, false, false, true);
        check("hinge round-trip", BlockState.doorHinge(hs));
        check("hinge default left", !BlockState.doorHinge(s));
        check("hinge preserved by withDoorOpen",
                BlockState.doorHinge(BlockState.withDoorOpen(hs, true)));
        check("right-hinge open N->W", FaceRenderer.doorPanelEdge(N, true, true) == W);
        check("right-hinge open W->S", FaceRenderer.doorPanelEdge(W, true, true) == S);
        check("right-hinge open S->E", FaceRenderer.doorPanelEdge(S, true, true) == E);
        check("right-hinge open E->N", FaceRenderer.doorPanelEdge(E, true, true) == N);
        check("right-hinge closed stays on facing edge",
                FaceRenderer.doorPanelEdge(S, false, true) == S);

        // right-hinge open facing N: panel swings to west edge x[0,T]
        float[][] rhOpened = BlockShape.DOOR.quads(
                BlockState.asDoor(BlockState.make(20), N, true, false, true));
        check("right-hinge open -X big face at west panel plane", allX(rhOpened[2], 0f));
        check("right-hinge open +X big face at x=T", allX(rhOpened[3], T));
        List<AABB> rhBox = BlockShape.DOOR.collisionBoxes(
                BlockState.asDoor(BlockState.make(20), N, true, false, true));
        check("right-hinge open box on west edge",
                rhBox.get(0).minX >= -1e-6f && rhBox.get(0).maxX <= T + 1e-6f);
        // and the left-hinge variant of the same state swings to the east edge
        List<AABB> lhBox = BlockShape.DOOR.collisionBoxes(
                BlockState.asDoor(BlockState.make(20), N, true, false, false));
        check("left-hinge open box on east edge",
                lhBox.get(0).minX >= 1f - T - 1e-6f && lhBox.get(0).maxX <= 1f + 1e-6f);

        // --- right hinge mirrors texture U (handle opposite the hinge) ---
        float[][] lhQuads = BlockShape.DOOR.quads(
                BlockState.asDoor(BlockState.make(20), S, false, false, false));
        float[][] rhQuads = BlockShape.DOOR.quads(
                BlockState.asDoor(BlockState.make(20), S, false, false, true));
        boolean mirrored = true;
        for (int f = 0; f < 6 && mirrored; f++)
            for (int i = 3; i < 30; i += 5)
                if (Math.abs(rhQuads[f][i] - (1f - lhQuads[f][i])) > 1e-6f) { mirrored = false; break; }
        check("right hinge mirrors U per-vertex", mirrored);

        // --- closed facing S: panel on south edge z[1-T,1] ---
        float[][] closed = BlockShape.DOOR.quads(BlockState.asDoor(BlockState.make(20), S, false, false));
        check("six quads", closed.length == 6);
        check("lower top seam degenerate", quadArea(closed[0]) == 0f);
        check("lower bottom strip present", quadArea(closed[1]) > 0f);
        // big -Z face (face 4) sits at z = 1-T
        check("-Z big face at south panel plane", allZ(closed[4], 1f - T));
        check("+Z big face at block boundary", allZ(closed[5], 1f));
        // big faces span the full texture
        check("big face full U", uSpan(closed[4]) > 0.99f);
        // thin -X edge gets a T-wide UV slice
        check("edge UV slice", Math.abs(uSpan(closed[2]) - T) < 1e-6f);

        // --- upper half: bottom seam degenerate, top strip present ---
        float[][] upper = BlockShape.DOOR.quads(BlockState.asDoor(BlockState.make(21), S, false, true));
        check("upper top strip present", quadArea(upper[0]) > 0f);
        check("upper bottom seam degenerate", quadArea(upper[1]) == 0f);

        // --- open facing S: panel swings to west edge x[0,T] ---
        float[][] opened = BlockShape.DOOR.quads(BlockState.asDoor(BlockState.make(20), S, true, false));
        check("open -X big face at west panel plane", allX(opened[2], 0f));
        check("open +X big face at x=T", allX(opened[3], T));
        check("open thin -Z edge", Math.abs(uSpan(opened[4]) - T) < 1e-6f);

        // --- collision matches panel ---
        List<AABB> closedBox = BlockShape.DOOR.collisionBoxes(BlockState.asDoor(BlockState.make(20), S, false, false));
        check("one collision box", closedBox.size() == 1);
        AABB cb = closedBox.get(0);
        check("closed box on south edge", cb.minZ >= 1f - T - 1e-6f && cb.maxZ <= 1f + 1e-6f);
        List<AABB> openBox = BlockShape.DOOR.collisionBoxes(BlockState.asDoor(BlockState.make(20), S, true, false));
        AABB ob = openBox.get(0);
        check("open box on west edge", ob.minX >= -1e-6f && ob.maxX <= T + 1e-6f);

        System.out.println("DoorShapeTest: all checks passed");
    }

    private static float quadArea(float[] q) {
        // 6 verts x 5 floats (x,y,z,u,v); cross product of the first tri.
        float ax = q[5] - q[0], ay = q[6] - q[1], az = q[7] - q[2];
        float bx = q[10] - q[0], by = q[11] - q[1], bz = q[12] - q[2];
        float cx = ay * bz - az * by, cy = az * bx - ax * bz, cz = ax * by - ay * bx;
        return (float) Math.sqrt(cx * cx + cy * cy + cz * cz) / 2f;
    }

    private static boolean allZ(float[] q, float z) {
        for (int i = 2; i < 30; i += 5) if (Math.abs(q[i] - z) > 1e-6f) return false;
        return true;
    }

    private static boolean allX(float[] q, float x) {
        for (int i = 0; i < 30; i += 5) if (Math.abs(q[i] - x) > 1e-6f) return false;
        return true;
    }

    private static float uSpan(float[] q) {
        float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
        for (int i = 3; i < 30; i += 5) { min = Math.min(min, q[i]); max = Math.max(max, q[i]); }
        return max - min;
    }

    private static void check(String name, boolean ok) {
        if (!ok) {
            System.out.println("FAIL: " + name);
            System.exit(1);
        }
    }
}
