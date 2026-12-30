package net.openvoxel.engine.rendering;

import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.Block;

public class FaceRenderer {
	public static final int[][] UAX = {
	    { 1, 0, 0}, { 1, 0, 0}, { 1, 0, 0}, { 1, 0, 0}, { 0, 0, 1}, { 0, 0, 1}
	};
	public static final int[][] VAX = {
	    { 0, 0, 1}, { 0, 0, 1}, { 0, 1, 0}, { 0, 1, 0}, { 0, 1, 0}, { 0, 1, 0}
	};
	public enum FaceVertices {
        TOP(new float[]{0,1,0,0,0,0,1,1,0,1,1,1,1,1,1,0,1,0,0,0,1,1,1,1,1,1,1,0,1,0}),
        BOTTOM(new float[]{0,0,0,0,0,1,0,0,1,0,1,0,1,1,1,0,0,0,0,0,1,0,1,1,1,0,0,1,0,1}),
        LEFT(new float[]{0,0,0,0,0,0,0,1,1,0,0,1,1,1,1,0,0,0,0,0,0,1,1,1,1,0,1,0,0,1}),
        RIGHT(new float[]{1,0,0,0,0,1,1,0,0,1,1,1,1,1,1,1,0,0,0,0,1,1,1,1,1,1,0,1,1,0}),
        FRONT(new float[]{0,0,0,0,0,0,1,0,0,1,1,1,0,1,1,0,0,0,0,0,1,1,0,1,1,1,0,0,1,0}),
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

    public static final float DOOR_T = 3f / 16f;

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

    public interface StateProbe {
        long at(int x, int y, int z);
    }

    public static float vertexAO(StateProbe probe, int gx, int gy, int gz, int face,
                                 float lx, float ly, float lz) {
        int ux = UAX[face][0],  uy = UAX[face][1],  uz = UAX[face][2];
        int vx = VAX[face][0],  vy = VAX[face][1],  vz = VAX[face][2];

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

    private static boolean isSolidState(long state) {
        net.openvoxel.engine.world.block.Block t =
                BlockRegistry.byId(BlockState.typeId(state));
        return t.isSolid() && !t.isFoliage(); // leaves don't cast AO
    }

    /**
     * Outward face of a quad, from its winding: the cross product of the first
     * two edges points out of the block, so a quad cut down to a half slab
     * still reports its true face instead of only matching a full cube side.
     */
    public static int faceOfQuad(float[] v) {
        float ax = v[5] - v[0], ay = v[6] - v[1], az = v[7] - v[2];
        float bx = v[10] - v[0], by = v[11] - v[1], bz = v[12] - v[2];
        float nx = ay * bz - az * by;
        float ny = az * bx - ax * bz;
        float nz = ax * by - ay * bx;
        float anx = Math.abs(nx), any = Math.abs(ny), anz = Math.abs(nz);
        if (anx < 1e-7f && any < 1e-7f && anz < 1e-7f) return -1;
        if (any >= anx && any >= anz) return ny > 0 ? 0 : 1;
        if (anx >= anz) return nx > 0 ? 3 : 2;
        return nz > 0 ? 5 : 4;
    }
}
