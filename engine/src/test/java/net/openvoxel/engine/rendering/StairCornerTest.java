package net.openvoxel.engine.rendering;

import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;
import net.openvoxel.engine.world.block.StairCorners;
import net.openvoxel.engine.physics.PhysicsEngine.AABB;

import java.io.File;
import java.util.List;

/**
 * Headless check of MC-style corner-stair resolution (wiki rule):
 * perpendicular stair on the LOW (tread) side -> inner 3/4 L; on the HIGH
 * side -> outer quarter. The quarter/L sits on the side of the partner's step.
 */
public final class StairCornerTest {

    private static final int N = 0, S = 1, E = 2, W = 3;

    public static void main(String[] args) {
        File dir = new File("build/staircorner-test");
        delete(dir);

        int straightLen = FaceRenderer.stairQuadsState(S, false, FaceRenderer.STAIR_STRAIGHT, 0).size();

        // --- Layout 1: A(west, facing S) + B(east, facing W). A sits on B's
        // LOW side facing perpendicular -> B becomes INNER: step = east half
        // + NW quarter (toward A's own step on A's north half). A stays straight.
        {
            World w = new World(1L, sub(dir, "a"));
            long a = BlockState.asStairs(BlockState.make(BlockType.STAIR.getId()), S, false);
            long b = BlockState.asStairs(BlockState.make(BlockType.STAIR.getId()), W, false);
            w.setBlock(1, 64, 1, new net.openvoxel.engine.world.AbstractBlock(a));
            w.setBlock(2, 64, 1, new net.openvoxel.engine.world.AbstractBlock(b));
            Chunk c = w.getChunk(0, 0);

            float[][] bq = ChunkMesher.cornerStairQuads(w, 0, 0, c, 2, 64, 1, b);
            check("inner L adds a step box", bq.length > straightLen);
            check("inner L covers NW quarter", hasStepVert(bq, true, true));
            check("inner L no SW quarter", !hasStepVert(bq, true, false));
            check("inner L keeps east half", hasStepVert(bq, false, true) && hasStepVert(bq, false, false));

            float[][] aq = ChunkMesher.cornerStairQuads(w, 0, 0, c, 1, 64, 1, a);
            check("partner stays straight", aq.length == straightLen);

            // Collision matches the mesh: base slab + east half + NW quarter.
            List<AABB> boxes = StairCorners.collisionBoxes(w, 2, 64, 1, b);
            check("inner collision has 3 boxes", boxes.size() == 3);
            check("inner collision east half", hasBox(boxes, 0.5f, 0f, 1f, 1f));
            check("inner collision NW quarter", hasBox(boxes, 0f, 0f, 0.5f, 0.5f));
        }

        // --- Layout 2: A(facing N) + C SOUTH of A facing E. C sits on A's
        // HIGH side facing perpendicular -> A becomes OUTER: step shortens to
        // the NW quarter (toward C's step on C's west half).
        {
            World w = new World(2L, sub(dir, "b"));
            long a = BlockState.asStairs(BlockState.make(BlockType.STAIR.getId()), N, false);
            long cc = BlockState.asStairs(BlockState.make(BlockType.STAIR.getId()), E, false);
            w.setBlock(1, 64, 1, new net.openvoxel.engine.world.AbstractBlock(a));
            w.setBlock(1, 64, 2, new net.openvoxel.engine.world.AbstractBlock(cc));
            Chunk c = w.getChunk(0, 0);

            float[][] aq = ChunkMesher.cornerStairQuads(w, 0, 0, c, 1, 64, 1, a);
            check("outer keeps straight quad count", aq.length == straightLen);
            check("outer step only SW quarter", hasStepVert(aq, true, false)
                && !hasStepVert(aq, true, true) && !hasStepVert(aq, false, true) && !hasStepVert(aq, false, false));

            // Collision matches: base slab + SW quarter only.
            List<AABB> boxes = StairCorners.collisionBoxes(w, 1, 64, 1, a);
            check("outer collision has 2 boxes", boxes.size() == 2);
            check("outer collision SW quarter", hasBox(boxes, 0f, 0.5f, 0.5f, 1f));
        }

        // --- Layout 3: canTakeShape — layout 1 plus a same-facing stair
        // continuing B's run to the north -> B's corner is suppressed.
        {
            World w = new World(3L, sub(dir, "c"));
            long a = BlockState.asStairs(BlockState.make(BlockType.STAIR.getId()), S, false);
            long b = BlockState.asStairs(BlockState.make(BlockType.STAIR.getId()), W, false);
            w.setBlock(1, 64, 1, new net.openvoxel.engine.world.AbstractBlock(a));
            w.setBlock(2, 64, 1, new net.openvoxel.engine.world.AbstractBlock(b));
            w.setBlock(2, 64, 0, new net.openvoxel.engine.world.AbstractBlock(b)); // same-facing stair north of B
            Chunk c = w.getChunk(0, 0);

            float[][] bq = ChunkMesher.cornerStairQuads(w, 0, 0, c, 2, 64, 1, b);
            check("run continuation suppresses corner", bq.length == straightLen);
        }

        System.out.println("PASS (stair corners: inner L / outer quarter / run suppression)");
    }

    /** Any step-top (y == 1) vertex in the given half: west/east x north/south. */
    private static boolean hasStepVert(float[][] quads, boolean west, boolean north) {
        for (float[] q : quads) {
            for (int i = 0; i < 6; i++) {
                float x = q[i * 5], y = q[i * 5 + 1], z = q[i * 5 + 2];
                if (y < 0.99f) continue;
                boolean inX = west ? x < 0.25f : x > 0.75f;
                boolean inZ = north ? z < 0.25f : z > 0.75f;
                if (inX && inZ) return true;
            }
        }
        return false;
    }

    private static void check(String name, boolean ok) {
        if (!ok) { System.out.println("FAIL: " + name); System.exit(1); }
        System.out.println("ok: " + name);
    }

    /** A step-level (top half) box with the given x/z footprint exists. */
    private static boolean hasBox(List<AABB> boxes, float x0, float z0, float x1, float z1) {
        for (AABB b : boxes) {
            if (Math.abs(b.minX - x0) < 1e-4 && Math.abs(b.minZ - z0) < 1e-4
                && Math.abs(b.maxX - x1) < 1e-4 && Math.abs(b.maxZ - z1) < 1e-4
                && b.minY > 0.49f) return true;
        }
        return false;
    }

    private static void delete(File f) {
        if (!f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) delete(k);
        f.delete();
    }

    private static File sub(File dir, String name) {
        File d = new File(dir, name);
        d.mkdirs();
        return d;
    }

    private StairCornerTest() {}
}
