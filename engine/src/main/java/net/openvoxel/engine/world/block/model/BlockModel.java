package net.openvoxel.engine.world.block.model;

import net.openvoxel.engine.physics.AABB;
import net.openvoxel.engine.rendering.FaceRenderer;
import net.openvoxel.engine.rendering.Texture;

import java.util.ArrayList;
import java.util.List;

/**
 * Baked geometry for one block shape: quads (6 verts x 5 floats each), the
 * collision boxes, the texture per quad and the outward face of every quad.
 * Everything the mesher, the collider and the icon renderer need comes from
 * here - there is no separate shape enum.
 */
public final class BlockModel {
    public final float[][] quads;
    public final List<AABB> collisionBoxes;
    public final Texture[] textures;
    public final int[] quadFaces;
    public final boolean noCull;
    public final AABB bounds;
    public final boolean fullCube;

    /** Corner index of the 4 unique corners inside a 6-vertex quad. */
    private static final int[] CORNERS = {0, 1, 2, 5};
    /** Which axis (0=x, 1=y, 2=z) each face index is normal to. */
    private static final int[] FACE_AXIS = {1, 1, 0, 0, 2, 2};

    public BlockModel(float[][] quads, List<AABB> collisionBoxes, Texture[] textures,
                      boolean noCull, AABB bounds) {
        this.quads = quads;
        this.collisionBoxes = collisionBoxes;
        this.textures = textures;
        this.quadFaces = new int[quads.length];
        for (int i = 0; i < quads.length; i++) {
            this.quadFaces[i] = FaceRenderer.faceOfQuad(quads[i]);
        }
        this.noCull = noCull;
        this.bounds = bounds;
        this.fullCube = bounds.minX < 1e-4f && bounds.minY < 1e-4f && bounds.minZ < 1e-4f
                && bounds.maxX > 1f - 1e-4f && bounds.maxY > 1f - 1e-4f && bounds.maxZ > 1f - 1e-4f;
    }

    // ---- transforms ----

    private interface PointMap { void map(float[] p); }

    private BlockModel remap(PointMap pm, boolean reverseWinding) {
        float[][] rq = new float[quads.length][];
        for (int i = 0; i < quads.length; i++) {
            float[] q = quads[i];
            float[] n = q.clone();
            for (int v = 0; v < 6; v++) {
                int o = v * 5;
                float[] p = {q[o], q[o + 1], q[o + 2]};
                pm.map(p);
                n[o] = p[0]; n[o + 1] = p[1]; n[o + 2] = p[2];
            }
            if (reverseWinding) {
                // [c0,c1,c2, c0,c2,c3] -> [c0,c3,c2, c0,c2,c1]
                for (int k = 0; k < 5; k++) {
                    float t = n[5 + k]; n[5 + k] = n[25 + k]; n[25 + k] = t;
                }
            }
            rq[i] = n;
        }
        List<AABB> rb = new ArrayList<>(collisionBoxes.size());
        for (AABB b : collisionBoxes) rb.add(mapBox(b, pm));
        return new BlockModel(rq, rb, textures, noCull, mapBox(bounds, pm));
    }

    private static AABB mapBox(AABB b, PointMap pm) {
        float[] p0 = {(float) b.minX, (float) b.minY, (float) b.minZ};
        float[] p1 = {(float) b.maxX, (float) b.maxY, (float) b.maxZ};
        pm.map(p0); pm.map(p1);
        return new AABB(Math.min(p0[0], p1[0]), Math.min(p0[1], p1[1]), Math.min(p0[2], p1[2]),
                        Math.max(p0[0], p1[0]), Math.max(p0[1], p1[1]), Math.max(p0[2], p1[2]));
    }

    /** Yaw around the block centre; flipY mirrors vertically (winding is fixed up). */
    public BlockModel rotated(int yawSteps, boolean flipY) {
        yawSteps &= 3;
        if (yawSteps == 0 && !flipY) return this;
        final int steps = yawSteps;
        return remap(p -> {
            float x = p[0] - 0.5f, y = p[1], z = p[2] - 0.5f;
            for (int s = 0; s < steps; s++) { float t = x; x = -z; z = t; }
            p[0] = x + 0.5f;
            p[1] = flipY ? 1f - y : y;
            p[2] = z + 0.5f;
        }, flipY);
    }

    /** Quarter turns around the X axis through the block centre. */
    public BlockModel rotateX(int steps) {
        steps &= 3;
        if (steps == 0) return this;
        final int n = steps;
        return remap(p -> {
            float x = p[0], y = p[1], z = p[2];
            for (int s = 0; s < n; s++) {
                float ny = 1f - z, nz = y;
                y = ny; z = nz;
            }
            p[0] = x; p[1] = y; p[2] = z;
        }, false);
    }

    /** Quarter turns around the Z axis through the block centre. */
    public BlockModel rotateZ(int steps) {
        steps &= 3;
        if (steps == 0) return this;
        final int n = steps;
        return remap(p -> {
            float x = p[0], y = p[1], z = p[2];
            for (int s = 0; s < n; s++) {
                float nx = 1f - y, ny = x;
                x = nx; y = ny;
            }
            p[0] = x; p[1] = y; p[2] = z;
        }, false);
    }

    /**
     * Clip the model to an axis-aligned box. Quads are clamped to the box (a
     * face outside the box slides onto the cut plane, which is what closes the
     * shape), UVs are interpolated so the texture does not squash.
     */
    public BlockModel cut(double x0, double y0, double z0, double x1, double y1, double z1) {
        float[] lo = {(float) x0, (float) y0, (float) z0};
        float[] hi = {(float) x1, (float) y1, (float) z1};
        List<float[]> outQ = new ArrayList<>();
        List<Texture> outT = new ArrayList<>();
        for (int i = 0; i < quads.length; i++) {
            float[] n = clipQuad(quads[i], lo, hi);
            if (n == null) continue;
            outQ.add(n);
            outT.add(textures.length > i ? textures[i] : null);
        }
        List<AABB> outB = new ArrayList<>();
        for (AABB b : collisionBoxes) {
            double ax0 = Math.max(b.minX, x0), ay0 = Math.max(b.minY, y0), az0 = Math.max(b.minZ, z0);
            double ax1 = Math.min(b.maxX, x1), ay1 = Math.min(b.maxY, y1), az1 = Math.min(b.maxZ, z1);
            if (ax1 - ax0 > 1e-5 && ay1 - ay0 > 1e-5 && az1 - az0 > 1e-5) {
                outB.add(new AABB(ax0, ay0, az0, ax1, ay1, az1));
            }
        }
        AABB nb = new AABB(Math.max(bounds.minX, x0), Math.max(bounds.minY, y0), Math.max(bounds.minZ, z0),
                           Math.min(bounds.maxX, x1), Math.min(bounds.maxY, y1), Math.min(bounds.maxZ, z1));
        return new BlockModel(outQ.toArray(new float[0][]), outB,
                outT.toArray(new Texture[0]), noCull, nb);
    }

    private static float[] clipQuad(float[] q, float[] lo, float[] hi) {
        float[][] p = new float[4][3];
        float[][] uv = new float[4][2];
        for (int k = 0; k < 4; k++) {
            int o = CORNERS[k] * 5;
            p[k][0] = q[o]; p[k][1] = q[o + 1]; p[k][2] = q[o + 2];
            uv[k][0] = q[o + 3]; uv[k][1] = q[o + 4];
        }
        float[] e1 = {p[1][0] - p[0][0], p[1][1] - p[0][1], p[1][2] - p[0][2]};
        float[] e2 = {p[3][0] - p[0][0], p[3][1] - p[0][1], p[3][2] - p[0][2]};
        float l1 = e1[0] * e1[0] + e1[1] * e1[1] + e1[2] * e1[2];
        float l2 = e2[0] * e2[0] + e2[1] * e2[1] + e2[2] * e2[2];
        if (l1 < 1e-9f || l2 < 1e-9f) return null;

        float[][] np = new float[4][3];
        float[][] nuv = new float[4][2];
        for (int k = 0; k < 4; k++) {
            for (int a = 0; a < 3; a++) {
                float v = p[k][a];
                np[k][a] = v < lo[a] ? lo[a] : (v > hi[a] ? hi[a] : v);
            }
            float dx = np[k][0] - p[0][0], dy = np[k][1] - p[0][1], dz = np[k][2] - p[0][2];
            float s = (dx * e1[0] + dy * e1[1] + dz * e1[2]) / l1;
            float t = (dx * e2[0] + dy * e2[1] + dz * e2[2]) / l2;
            nuv[k][0] = uv[0][0] + s * (uv[1][0] - uv[0][0]) + t * (uv[3][0] - uv[0][0]);
            nuv[k][1] = uv[0][1] + s * (uv[1][1] - uv[0][1]) + t * (uv[3][1] - uv[0][1]);
        }

        float ax = np[1][0] - np[0][0], ay = np[1][1] - np[0][1], az = np[1][2] - np[0][2];
        float bx = np[3][0] - np[0][0], by = np[3][1] - np[0][1], bz = np[3][2] - np[0][2];
        float cx = ay * bz - az * by, cy = az * bx - ax * bz, cz = ax * by - ay * bx;
        if (cx * cx + cy * cy + cz * cz < 1e-12f) return null;

        float[] out = new float[30];
        int[] order = {0, 1, 2, 0, 2, 3};
        for (int v = 0; v < 6; v++) {
            int k = order[v];
            int o = v * 5;
            out[o] = np[k][0]; out[o + 1] = np[k][1]; out[o + 2] = np[k][2];
            out[o + 3] = nuv[k][0]; out[o + 4] = nuv[k][1];
        }
        return out;
    }

    /**
     * Concatenate models into one. A quad that sits on the same plane as an
     * opposite-facing quad of another part and is fully covered by it is
     * dropped - that is the shared seam between two cut pieces (a stair's
     * step bottom against the base slab top).
     */
    public static BlockModel union(BlockModel... parts) {
        List<float[]> qs = new ArrayList<>();
        List<Texture> ts = new ArrayList<>();
        List<Integer> owner = new ArrayList<>();
        List<AABB> bs = new ArrayList<>();
        boolean noCull = false;
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
        for (int pi = 0; pi < parts.length; pi++) {
            BlockModel m = parts[pi];
            if (m == null) continue;
            noCull |= m.noCull;
            for (int i = 0; i < m.quads.length; i++) {
                qs.add(m.quads[i]);
                ts.add(m.textures.length > i ? m.textures[i] : null);
                owner.add(pi);
            }
            bs.addAll(m.collisionBoxes);
            minX = Math.min(minX, m.bounds.minX); minY = Math.min(minY, m.bounds.minY);
            minZ = Math.min(minZ, m.bounds.minZ);
            maxX = Math.max(maxX, m.bounds.maxX); maxY = Math.max(maxY, m.bounds.maxY);
            maxZ = Math.max(maxZ, m.bounds.maxZ);
        }
        if (qs.isEmpty()) {
            return new BlockModel(new float[0][], bs, new Texture[0], noCull,
                    new AABB(0, 0, 0, 1, 1, 1));
        }
        int n = qs.size();
        int[] faces = new int[n];
        for (int i = 0; i < n; i++) faces[i] = FaceRenderer.faceOfQuad(qs.get(i));
        boolean[] drop = new boolean[n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n && !drop[i]; j++) {
                if (owner.get(i).equals(owner.get(j))) continue;
                if (coveredBy(qs.get(i), faces[i], qs.get(j), faces[j])) drop[i] = true;
            }
        }
        List<float[]> oq = new ArrayList<>();
        List<Texture> ot = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (drop[i]) continue;
            oq.add(qs.get(i));
            ot.add(ts.get(i));
        }
        return new BlockModel(oq.toArray(new float[0][]), bs, ot.toArray(new Texture[0]), noCull,
                new AABB(minX, minY, minZ, maxX, maxY, maxZ));
    }

    private static boolean coveredBy(float[] a, int faceA, float[] b, int faceB) {
        if (faceA < 0 || faceB < 0) return false;
        if ((faceA ^ 1) != faceB) return false;
        int axis = FACE_AXIS[faceA];
        float[] ba = quadBounds(a), bb = quadBounds(b);
        if (Math.abs(ba[axis * 2] - bb[axis * 2]) > 1e-4f) return false;
        for (int k = 0; k < 3; k++) {
            if (k == axis) continue;
            if (ba[k * 2] < bb[k * 2] - 1e-4f) return false;
            if (ba[k * 2 + 1] > bb[k * 2 + 1] + 1e-4f) return false;
        }
        return true;
    }

    private static float[] quadBounds(float[] q) {
        float[] b = {Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE,
                     Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int v = 0; v < 6; v++) {
            int o = v * 5;
            for (int a = 0; a < 3; a++) {
                float c = q[o + a];
                if (c < b[a * 2]) b[a * 2] = c;
                if (c > b[a * 2 + 1]) b[a * 2 + 1] = c;
            }
        }
        return b;
    }

    public BlockModel doorPanel(int facing, boolean open, boolean hingeRight) {
        int edge = FaceRenderer.doorPanelEdge(facing, open, hingeRight);
        float[][] rq = new float[quads.length][];
        for (int i = 0; i < quads.length; i++) {
            float[] q = quads[i];
            float[] n = q.clone();
            for (int v = 0; v < 6; v++) {
                int o = v * 5;
                float x = q[o], y = q[o + 1], z = q[o + 2];
                switch (edge) {
                    case 1: z = 1f - z; break;
                    case 2: { float nx = 1f - z; z = x; x = nx; break; }
                    case 3: { float nx = z; z = 1f - x; x = nx; break; }
                    default: break;
                }
                n[o] = x; n[o + 1] = y; n[o + 2] = z;
                if (hingeRight) n[o + 3] = 1f - q[o + 3];
            }
            rq[i] = n;
        }
        List<AABB> rb = new ArrayList<>(collisionBoxes.size());
        for (AABB b : collisionBoxes) rb.add(doorBox(b, edge));
        return new BlockModel(rq, rb, textures, noCull, doorBox(bounds, edge));
    }

    private static AABB doorBox(AABB b, int edge) {
        double x0 = b.minX, z0 = b.minZ, x1 = b.maxX, z1 = b.maxZ;
        switch (edge) {
            case 1: z0 = 1 - b.maxZ; z1 = 1 - b.minZ; break;
            case 2: x0 = 1 - b.maxZ; x1 = 1 - b.minZ; z0 = b.minX; z1 = b.maxX; break;
            case 3: x0 = b.minZ; x1 = b.maxZ; z0 = 1 - b.maxX; z1 = 1 - b.minX; break;
            default: break;
        }
        return new AABB(x0, b.minY, z0, x1, b.maxY, z1);
    }

    public Texture textureForFace(int face) {
        if (textures == null || textures.length == 0) return null;
        for (int i = 0; i < quads.length && i < textures.length; i++) {
            if (quadFaces[i] == face && textures[i] != null) return textures[i];
        }
        for (Texture t : textures) {
            if (t != null) return t;
        }
        return null;
    }
}
