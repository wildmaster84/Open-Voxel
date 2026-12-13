package net.openvoxel.engine.rendering;

import java.util.ArrayList;
import java.util.List;

import net.openvoxel.engine.world.AbstractBlock;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.AbstractBlock.Facing;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

public class FaceRenderer {
	public static final int[][] UAX = {
	    { 1, 0, 0}, { 1, 0, 0}, { 1, 0, 0}, { 1, 0, 0}, { 0, 0, 1}, { 0, 0, 1}
	};
	public static final int[][] VAX = {
	    { 0, 0, 1}, { 0, 0, 1}, { 0, 1, 0}, { 0, 1, 0}, { 0, 1, 0}, { 0, 1, 0}
	};
	public enum FaceVertices {
        TOP(new float[]{0,1,0,0,0,1,1,0,1,0,1,1,1,1,1,0,1,0,0,0,1,1,1,1,1,0,1,1,0,1}),
        BOTTOM(new float[]{0,0,0,0,0,1,0,0,1,0,1,0,1,1,1,0,0,0,0,0,1,0,1,1,1,0,0,1,0,1}),
        LEFT(new float[]{0,0,0,0,0,0,0,1,1,0,0,1,1,1,1,0,0,0,0,0,0,1,1,1,1,0,1,0,0,1}),
        RIGHT(new float[]{1,0,0,0,0,1,0,1,1,0,1,1,1,1,1,1,0,0,0,0,1,1,1,1,1,1,1,0,0,1}),
        FRONT(new float[]{0,0,0,0,0,1,0,0,1,0,1,1,0,1,1,0,0,0,0,0,1,1,0,1,1,0,1,0,0,1}),
        BACK(new float[]{0,0,1,0,0,1,0,1,1,0,1,1,1,1,1,0,0,1,0,0,1,1,1,1,1,0,1,1,0,1});
    	
    	private final float[] vertices;

        FaceVertices(float[] vertices) {
            this.vertices = vertices;
        }

        public static float[] get(int face) {
        	switch(face) {
        	case 0: return TOP.vertices;
        	case 1: return BOTTOM.vertices;
        	case 2: return LEFT.vertices;
        	case 3: return RIGHT.vertices;
        	case 4: return FRONT.vertices;
        	case 5: return BACK.vertices;
        	default: return new float[]{};
        	}
        }
    };

    public enum FaceDirection {
        TOP(0, 1, 0),
        BOTTOM(0, -1, 0),
        LEFT(-1, 0, 0),
        RIGHT(1, 0, 0),
        FRONT(0, 0, -1),
        BACK(0, 0, 1);

        public final int dx, dy, dz;

        FaceDirection(int dx, int dy, int dz) {
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
        }

        public int[] toArray() {
            return new int[] { dx, dy, dz };
        }
        private static final int[][] CACHED = {
            TOP.toArray(), BOTTOM.toArray(), LEFT.toArray(),
            RIGHT.toArray(), FRONT.toArray(), BACK.toArray()
        };
        public static int[] get(int face) {
            return (face >= 0 && face < 6) ? CACHED[face] : CACHED[0];
        }
    }

    private static float[] writeQuad(
            float x0,float y0,float z0, float u0,float v0,
            float x1,float y1,float z1, float u1,float v1,
            float x2,float y2,float z2, float u2,float v2,
            float x3,float y3,float z3, float u3,float v3
    ) {
        float[] o = new float[30];
        int i=0;
        o[i++]=x0; o[i++]=y0; o[i++]=z0; o[i++]=u0; o[i++]=v0;
        o[i++]=x1; o[i++]=y1; o[i++]=z1; o[i++]=u1; o[i++]=v1;
        o[i++]=x2; o[i++]=y2; o[i++]=z2; o[i++]=u2; o[i++]=v2;
        o[i++]=x0; o[i++]=y0; o[i++]=z0; o[i++]=u0; o[i++]=v0;
        o[i++]=x2; o[i++]=y2; o[i++]=z2; o[i++]=u2; o[i++]=v2;
        o[i++]=x3; o[i++]=y3; o[i++]=z3; o[i++]=u3; o[i++]=v3;
        return o;
    }

    public static List<float[]> slabQuads(boolean topHalf) {
        float y0 = topHalf ? 0.5f : 0.0f;
        float y1 = y0 + 0.5f;

        ArrayList<float[]> quads = new ArrayList<>(6);

        // Top
        quads.add(writeQuad(
            0f, y1, 1f,  0f, 1f,
            1f, y1, 1f,  1f, 1f,
            1f, y1, 0f,  1f, 0f,
            0f, y1, 0f,  0f, 0f
        ));

        // Bottom
        quads.add(writeQuad(
            0f, y0, 0f,  0f, 0f,
            1f, y0, 0f,  1f, 0f,
            1f, y0, 1f,  1f, 1f,
            0f, y0, 1f,  0f, 1f
        ));

        // -X side
        quads.add(writeQuad(
            0f, y0, 0f,  0f, y0,
            0f, y0, 1f,  1f, y0,
            0f, y1, 1f,  1f, y1,
            0f, y1, 0f,  0f, y1
        ));
        // +X side
        quads.add(writeQuad(
            1f, y0, 1f,  1f, y0,
            1f, y0, 0f,  0f, y0,
            1f, y1, 0f,  0f, y1,
            1f, y1, 1f,  1f, y1
        ));
        // -Z side
        quads.add(writeQuad(
            1f, y0, 0f,  1f, y0,
            0f, y0, 0f,  0f, y0,
            0f, y1, 0f,  0f, y1,
            1f, y1, 0f,  1f, y1
        ));
        // +Z side
        quads.add(writeQuad(
            0f, y0, 1f,  0f, y0,
            1f, y0, 1f,  1f, y0,
            1f, y1, 1f,  1f, y1,
            0f, y1, 1f,  0f, y1
        ));

        return quads;
    }

    // ---- stairs ----

    /** Corner shape kinds for stairQuadsState. */
    public static final int STAIR_STRAIGHT = 0, STAIR_INNER = 1, STAIR_OUTER = 2;

    private static final java.util.Map<Integer, List<float[]>> STAIR_VARIANT_CACHE =
        new java.util.concurrent.ConcurrentHashMap<>();

    public static List<float[]> stairQuads(Facing facing, boolean upsideDown) {
        int dir;
        switch (facing) {
            case SOUTH: dir = 1; break;
            case NORTH: dir = 0; break;
            case EAST:  dir = 2; break;
            default:    dir = 3; break; // WEST
        }
        return stairQuadsFromBoxes(upsideDown, List.of(halfBox(dir)));
    }

    /**
     * Corner-aware stair quads in STATE-facing space
     * (0=N/-Z, 1=S/+Z, 2=E/+X, 3=W/-X). The stair's low side faces `facing`;
     * its step sits on the opposite (back) half.
     * kind: STAIR_STRAIGHT / STAIR_INNER / STAIR_OUTER.
     * side: facing value (0-3) the quarter step extends toward (inner: the
     * front-quarter extension; outer: which back quarter survives). Ignored
     * for straight. Variants are cached — 4 facings x 2 up/down x 3 kinds x 4 sides.
     */
    public static List<float[]> stairQuadsState(int facing, boolean upsideDown, int kind, int side) {
        int key = (facing & 3) | (upsideDown ? 4 : 0) | (kind << 3) | ((side & 3) << 5);
        return STAIR_VARIANT_CACHE.computeIfAbsent(key,
            k -> buildStairQuadsState(facing, upsideDown, kind, side));
    }

    private static List<float[]> buildStairQuadsState(int facing, boolean upsideDown, int kind, int side) {
        return stairQuadsFromBoxes(upsideDown, stairStepBoxes(facing, kind, side));
    }

    /**
     * Step-box footprints {x0, z0, x1, z1} for a stair variant — the single
     * source of truth shared by the mesher (quads) and physics (collision
     * boxes). kind: STAIR_STRAIGHT / STAIR_INNER / STAIR_OUTER.
     */
    public static List<float[]> stairStepBoxes(int facing, int kind, int side) {
        int back = facing ^ 1;
        List<float[]> steps = new ArrayList<>(2);
        switch (kind) {
            case STAIR_INNER:
                steps.add(halfBox(back));
                steps.add(intersect(halfBox(facing), halfBox(side)));
                break;
            case STAIR_OUTER:
                steps.add(intersect(halfBox(back), halfBox(side)));
                break;
            default: // STAIR_STRAIGHT
                steps.add(halfBox(back));
        }
        return steps;
    }

    /** Half-block footprint {x0, z0, x1, z1} toward the given state-facing dir. */
    private static float[] halfBox(int dir) {
        switch (dir & 3) {
            case 0:  return new float[]{0f,   0f,   1f,   0.5f}; // N: z 0..0.5
            case 1:  return new float[]{0f,   0.5f, 1f,   1f  }; // S: z 0.5..1
            case 2:  return new float[]{0.5f, 0f,   1f,   1f  }; // E: x 0.5..1
            default: return new float[]{0f,   0f,   0.5f, 1f  }; // W: x 0..0.5
        }
    }

    private static float[] intersect(float[] a, float[] b) {
        return new float[]{Math.max(a[0], b[0]), Math.max(a[1], b[1]),
                           Math.min(a[2], b[2]), Math.min(a[3], b[3])};
    }

    /**
     * Generic stair builder: full-footprint base slab + step boxes (each
     * {x0, z0, x1, z1}, y from the up/down half). Straight stair = one half
     * box; inner corner = half + quarter; outer corner = quarter. Base slab
     * always emits its bottom; step boxes only when upside-down (otherwise
     * the step bottom is buried in the base slab).
     */
    public static List<float[]> stairQuadsFromBoxes(boolean upsideDown, List<float[]> stepBoxes) {
        final float y0a = upsideDown ? 0.5f : 0.0f;
        final float y1a = upsideDown ? 1.0f : 0.5f;
        final float y0b = upsideDown ? 0.0f : 0.5f;
        final float y1b = upsideDown ? 0.5f : 1.0f;
        ArrayList<float[]> quads = new ArrayList<>(6 + 6 * stepBoxes.size());
        appendBoxQuads(quads, 0f, y0a, 0f, 1f, y1a, 1f, true);
        for (float[] b : stepBoxes) {
            appendBoxQuads(quads, b[0], y0b, b[1], b[2], y1b, b[3], upsideDown);
        }
        return quads;
    }

    /** Six box quads (top, bottom?, -X, +X, -Z, +Z) with the stair family's
     *  winding + UV conventions (side U along the horizontal axis, V = Y). */
    private static void appendBoxQuads(List<float[]> quads,
                                       float x0, float y0, float z0,
                                       float x1, float y1, float z1,
                                       boolean includeBottom) {
        // Top
        quads.add(writeQuad(
            x0,y1,z1, x0,z1,
            x1,y1,z1, x1,z1,
            x1,y1,z0, x1,z0,
            x0,y1,z0, x0,z0
        ));
        // Bottom
        if (includeBottom) {
            quads.add(writeQuad(
                x0,y0,z0, x0,z0,
                x1,y0,z0, x1,z0,
                x1,y0,z1, x1,z1,
                x0,y0,z1, x0,z1
            ));
        }
        // -X
        quads.add(writeQuad(
            x0,y0,z0, z0,y0,
            x0,y0,z1, z1,y0,
            x0,y1,z1, z1,y1,
            x0,y1,z0, z0,y1
        ));
        // +X
        quads.add(writeQuad(
            x1,y0,z1, z1,y0,
            x1,y0,z0, z0,y0,
            x1,y1,z0, z0,y1,
            x1,y1,z1, z1,y1
        ));
        // -Z
        quads.add(writeQuad(
            x1,y0,z0, x1,y0,
            x0,y0,z0, x0,y0,
            x0,y1,z0, x0,y1,
            x1,y1,z0, x1,y1
        ));
        // +Z
        quads.add(writeQuad(
            x0,y0,z1, x0,y0,
            x1,y0,z1, x1,y0,
            x1,y1,z1, x1,y1,
            x0,y1,z1, x0,y1
        ));
    }
    
    private static boolean isSolidState(long state) {
        BlockType t = BlockType.fromId(BlockState.typeId(state));
        return t.isSolid() && !t.isFoliage(); // leaves don't cast AO
    }

    // ---- doors ----

    /** Door panel thickness (MC uses 3/16). */
    public static final float DOOR_T = 3f / 16f;

    /**
     * Panel edge (state-facing space: 0=N/-Z, 1=S/+Z, 2=E/+X, 3=W/-X) the
     * door's thin panel hugs. Closed: the facing edge itself (panel toward
     * the player who placed it). Open: rotated 90° around the hinge.
     * Left hinge (viewed from outside): N→E, E→S, S→W, W→N.
     * Right hinge (mirror):                      N→W, W→S, S→E, E→N.
     */
    public static int doorPanelEdge(int facing, boolean open) {
        return doorPanelEdge(facing, open, false);
    }

    public static int doorPanelEdge(int facing, boolean open, boolean hingeRight) {
        if (!open) return facing & 3;
        if (!hingeRight) {
            switch (facing & 3) {
                case 0:  return 2; // N -> E
                case 2:  return 1; // E -> S
                case 1:  return 3; // S -> W
                default: return 0; // W -> N
            }
        } else {
            switch (facing & 3) {
                case 0:  return 3; // N -> W
                case 3:  return 1; // W -> S
                case 1:  return 2; // S -> E
                default: return 0; // E -> N
            }
        }
    }

    /** Panel footprint {x0, z0, x1, z1} for an edge (shared by quads + collision). */
    private static float[] doorBox2D(int edge) {
        final float T = DOOR_T;
        switch (edge & 3) {
            case 0:  return new float[]{0f,   0f,   1f,   T  }; // N: z 0..T
            case 1:  return new float[]{0f,   1f-T, 1f,   1f }; // S: z 1-T..1
            case 2:  return new float[]{1f-T, 0f,   1f,   1f }; // E: x 1-T..1
            default: return new float[]{0f,   0f,   T,    1f }; // W: x 0..T
        }
    }

    /**
     * Door quads in strict face order 0-5 (top, bottom, -X, +X, -Z, +Z) so the
     * mesher's quad-index == face-index assumption holds. UVs are box-relative:
     * the two big panel faces get the full 0..1 texture, thin edges get a
     * 0..DOOR_T slice (MC door-edge style). The seam between lower and upper
     * halves is a degenerate (zero-area) quad: lower half drops its top strip,
     * upper half drops its bottom strip, so the shared plane never z-fights.
     */
    public static List<float[]> doorQuads(int facing, boolean open, boolean upper) {
        return doorQuads(facing, open, upper, false);
    }

    public static List<float[]> doorQuads(int facing, boolean open, boolean upper, boolean hingeRight) {
        float[] b = doorBox2D(doorPanelEdge(facing, open, hingeRight));
        float x0 = b[0], z0 = b[1], x1 = b[2], z1 = b[3];
        float y0 = 0f, y1 = 1f;

        List<float[]> quads = new ArrayList<>(6);

        // Top (face 0) — degenerate on the lower half (interior seam).
        quads.add(upper
            ? writeQuad(
                x0,y1,z1, x0-x0,z1-z0,
                x1,y1,z1, x1-x0,z1-z0,
                x1,y1,z0, x1-x0,z0-z0,
                x0,y1,z0, x0-x0,z0-z0)
            : degenQuad());
        // Bottom (face 1) — degenerate on the upper half (interior seam).
        quads.add(!upper
            ? writeQuad(
                x0,y0,z0, x0-x0,z0-z0,
                x1,y0,z0, x1-x0,z0-z0,
                x1,y0,z1, x1-x0,z1-z0,
                x0,y0,z1, x0-x0,z1-z0)
            : degenQuad());
        // -X (face 2)
        quads.add(writeQuad(
            x0,y0,z0, z0-z0,y0,
            x0,y0,z1, z1-z0,y0,
            x0,y1,z1, z1-z0,y1,
            x0,y1,z0, z0-z0,y1
        ));
        // +X (face 3)
        quads.add(writeQuad(
            x1,y0,z1, z1-z0,y0,
            x1,y0,z0, z0-z0,y0,
            x1,y1,z0, z0-z0,y1,
            x1,y1,z1, z1-z0,y1
        ));
        // -Z (face 4)
        quads.add(writeQuad(
            x1,y0,z0, x1-x0,y0,
            x0,y0,z0, x0-x0,y0,
            x0,y1,z0, x0-x0,y1,
            x1,y1,z0, x1-x0,y1
        ));
        // +Z (face 5)
        quads.add(writeQuad(
            x0,y0,z1, x0-x0,y0,
            x1,y0,z1, x1-x0,y0,
            x1,y1,z1, x1-x0,y1,
            x0,y1,z1, x0-x0,y1
        ));

        // Right hinge mirrors the texture horizontally (MC door rule), so the
        // handle sits opposite the hinge instead of on top of it.
        if (hingeRight) {
            for (float[] q : quads)
                for (int i = 3; i < q.length; i += 5) q[i] = 1f - q[i];
        }
        return quads;
    }

    /** Zero-area quad: rasterizes to nothing but keeps face indices aligned. */
    private static float[] degenQuad() {
        return writeQuad(0,0,0, 0,0, 0,0,0, 0,0, 0,0,0, 0,0, 0,0,0, 0,0);
    }

    /** Door collision box (single thin AABB at the panel edge). */
    public static net.openvoxel.engine.physics.PhysicsEngine.AABB doorCollisionBox(int facing, boolean open) {
        return doorCollisionBox(facing, open, false);
    }

    public static net.openvoxel.engine.physics.PhysicsEngine.AABB doorCollisionBox(int facing, boolean open, boolean hingeRight) {
        float[] b = doorBox2D(doorPanelEdge(facing, open, hingeRight));
        return new net.openvoxel.engine.physics.PhysicsEngine.AABB(b[0], 0f, b[1], b[2], 1f, b[3]);
    }

    /**
     * AO for one vertex of a boundary model quad, derived from the vertex's
     * block-local position on the face plane instead of a corner index.
     * Immune to quad winding and rotated/flipped
     * model geometry. gx,gy,gz = the neighbor cell outside the face.
     */
    /** State probe for AO: the mesher passes its per-mesh neighborhood
     *  context so the 3 probes per vertex index a resolved chunk grid
     * instead of paying the world chunk-map hash each time. */
    public interface StateProbe {
        long at(int x, int y, int z);
    }

    public static float vertexAO(StateProbe probe, int gx, int gy, int gz, int face,
                                 float lx, float ly, float lz) {
        int ux = UAX[face][0],  uy = UAX[face][1],  uz = UAX[face][2];
        int vx = VAX[face][0],  vy = VAX[face][1],  vz = VAX[face][2];

        // Project the local position onto the two tangent axes: 0 -> -1, 1 -> +1.
        int uSign = (lx * ux + ly * uy + lz * uz) < 0.5f ? -1 : 1;
        int vSign = (lx * vx + ly * vy + lz * vz) < 0.5f ? -1 : 1;

        int sx1x = gx + uSign*ux, sx1y = gy + uSign*uy, sx1z = gz + uSign*uz;
        int sx2x = gx + vSign*vx, sx2y = gy + vSign*vy, sx2z = gz + vSign*vz;
        int scx  = sx1x + vSign*vx, scy = sx1y + vSign*vy, scz = sx1z + vSign*vz;

        boolean s1 = isSolidState(probe.at(sx1x, sx1y, sx1z));
        boolean s2 = isSolidState(probe.at(sx2x, sx2y, sx2z));
        boolean sc = isSolidState(probe.at(scx , scy , scz ));

        int occ = (s1?1:0) + (s2?1:0) + (sc?1:0);
        if (s1 && s2)      return 0.40f;
        if (occ == 2)      return 0.60f;
        if (occ == 1)      return 0.80f;
        return 1.00f;
    }

    /**
     * Outward face of a baked 6-vert quad, or -1 for interior quads (stair
     * steps' vertical faces). Derived from position, not winding: a quad is
     * only cullable when all its verts lie on one block boundary plane
     * (x=0, x=1, y=0, y=1, z=0, z=1). Static quad tables precompute this
     * once at class init (see BlockShape.faceIndices); the mesher calls it
     * only as the fallback for dynamic/custom shapes.
     */
    public static int faceOfQuad(float[] v) {
        final float e = 1e-4f;
        boolean x0 = true, x1 = true, y0 = true, y1 = true, z0 = true, z1 = true;
        for (int i = 0; i < 6; i++) {
            float x = v[i * 5], y = v[i * 5 + 1], z = v[i * 5 + 2];
            if (Math.abs(x) > e)     x0 = false;
            if (Math.abs(x - 1) > e) x1 = false;
            if (Math.abs(y) > e)     y0 = false;
            if (Math.abs(y - 1) > e) y1 = false;
            if (Math.abs(z) > e)     z0 = false;
            if (Math.abs(z - 1) > e) z1 = false;
        }
        if (y1) return 0; // top
        if (y0) return 1; // bottom
        if (x0) return 2; // left
        if (x1) return 3; // right
        if (z0) return 4; // front
        if (z1) return 5; // back
        return -1;
    }

    /** Vertical slab quads: half-block panel facing one cardinal.
     *  facing: 0=NORTH (-Z), 1=SOUTH (+Z), 2=EAST (+X), 3=WEST (-X).
     *  The slab occupies the half closer to the facing direction. */
    public static List<float[]> verticalSlabQuads(int facing) {
        // Facing direction determines which half of the block the slab occupies
        float x0, x1, z0, z1;
        switch (facing) {
            case 0: // NORTH: front half (z=0..0.5)
                x0 = 0f; x1 = 1f; z0 = 0f; z1 = 0.5f; break;
            case 1: // SOUTH: back half (z=0.5..1)
                x0 = 0f; x1 = 1f; z0 = 0.5f; z1 = 1f; break;
            case 2: // EAST: right half (x=0.5..1)
                x0 = 0.5f; x1 = 1f; z0 = 0f; z1 = 1f; break;
            case 3: // WEST: left half (x=0..0.5)
            default:
                x0 = 0f; x1 = 0.5f; z0 = 0f; z1 = 1f; break;
        }
        List<float[]> quads = new ArrayList<>(6);
        // Top face (full-width)
        quads.add(writeQuad(
            x0, 1f, z0,  x0, z0,
            x1, 1f, z0,  x1, z0,
            x1, 1f, z1,  x1, z1,
            x0, 1f, z1,  x0, z1
        ));
        // Bottom face (full-width)
        quads.add(writeQuad(
            x0, 0f, z1,  x0, z1,
            x1, 0f, z1,  x1, z1,
            x1, 0f, z0,  x1, z0,
            x0, 0f, z0,  x0, z0
        ));
        // Front face (the slab's outward face) - full height
        quads.add(writeQuad(
            x0, 0f, z0,  x0, 0f,
            x1, 0f, z0,  x1, 0f,
            x1, 1f, z0,  x1, 1f,
            x0, 1f, z0,  x0, 1f
        ));
        // Back face (the slab's inward face) - full height
        quads.add(writeQuad(
            x1, 0f, z1,  x1, 0f,
            x0, 0f, z1,  x0, 0f,
            x0, 1f, z1,  x0, 1f,
            x1, 1f, z1,  x1, 1f
        ));
        // Left side face
        quads.add(writeQuad(
            x0, 0f, z1,  z1, 0f,
            x0, 0f, z0,  z0, 0f,
            x0, 1f, z0,  z0, 1f,
            x0, 1f, z1,  z1, 1f
        ));
        // Right side face
        quads.add(writeQuad(
            x1, 0f, z0,  z0, 0f,
            x1, 0f, z1,  z1, 0f,
            x1, 1f, z1,  z1, 1f,
            x1, 1f, z0,  z0, 1f
        ));
        return quads;
    }

}
