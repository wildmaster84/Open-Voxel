package net.openvoxel.engine.world.block.model;

import net.openvoxel.engine.physics.PhysicsEngine.AABB;
import net.openvoxel.engine.rendering.Texture;

import java.util.ArrayList;
import java.util.List;

/**
 * A baked block model: geometry quads + collision boxes, loaded from a
 * BlockBench-style JSON file (or built-in for the base cube).
 *
 * One quad = 6 vertices x 5 floats (x,y,z,u,v), same layout the mesher
 * already consumes for slabs/stairs. Quads are in block-local [0..1] space.
 */
public final class BlockModel {
    /** 6-vertex quad: (c0,c1,c2, c0,c2,c3), each vertex x,y,z,u,v. */
    public final float[][] quads;
    /** Local [0..1] collision boxes. */
    public final List<AABB> collisionBoxes;
    /** Per-quad texture (parallel to quads). */
    public final Texture[] textures;
    /** True if faces should never be culled against neighbors (cross shapes). */
    public final boolean noCull;
    /** Model AABB for light-opacity / face-cull decisions. */
    public final AABB bounds;
    /** True when the baked geometry fills the whole block (cullable/occluding). */
    public final boolean fullCube;

    public BlockModel(float[][] quads, List<AABB> collisionBoxes, Texture[] textures, boolean noCull, AABB bounds) {
        this.quads = quads;
        this.collisionBoxes = collisionBoxes;
        this.textures = textures;
        this.noCull = noCull;
        this.bounds = bounds;
        this.fullCube = bounds.minX < 1e-4f && bounds.minY < 1e-4f && bounds.minZ < 1e-4f
                && bounds.maxX > 1f - 1e-4f && bounds.maxY > 1f - 1e-4f && bounds.maxZ > 1f - 1e-4f;
    }

    /**
     * Returns a rotated copy: yawSteps (0-3) x 90° around the block center
     * (step 1 turns a north-facing feature toward east), plus optional
     * vertical flip for upside-down placement. Exact for 90° steps.
     * Rotated models share the same Texture[] references.
     */
    public BlockModel rotated(int yawSteps, boolean flipY) {
        yawSteps &= 3;
        if (yawSteps == 0 && !flipY) return this;

        float[][] rq = new float[quads.length][];
        for (int i = 0; i < quads.length; i++) {
            float[] q = quads[i];
            float[] n = q.clone();
            for (int v = 0; v < 6; v++) {
                int o = v * 5;
                float x = q[o] - 0.5f, y = q[o + 1], z = q[o + 2] - 0.5f;
                for (int s = 0; s < yawSteps; s++) { float t = x; x = -z; z = t; }
                n[o]     = x + 0.5f;
                n[o + 1] = flipY ? 1f - y : y;
                n[o + 2] = z + 0.5f;
            }
            rq[i] = n;
        }

        List<AABB> rb = new ArrayList<>(collisionBoxes.size());
        for (AABB b : collisionBoxes) rb.add(rotateAABB(b, yawSteps, flipY));
        return new BlockModel(rq, rb, textures, noCull, rotateAABB(bounds, yawSteps, flipY));
    }

    private static AABB rotateAABB(AABB b, int yawSteps, boolean flipY) {
        double x0 = b.minX - 0.5, z0 = b.minZ - 0.5;
        double x1 = b.maxX - 0.5, z1 = b.maxZ - 0.5;
        for (int s = 0; s < yawSteps; s++) {
            double nx0 = -z1, nx1 = -z0; // (x,z) -> (-z,x) flips x range order
            z0 = x0; z1 = x1;
            x0 = nx0; x1 = nx1;
        }
        double y0 = flipY ? 1 - b.maxY : b.minY;
        double y1 = flipY ? 1 - b.minY : b.maxY;
        return new AABB(x0 + 0.5, y0, z0 + 0.5, x1 + 0.5, y1, z1 + 0.5);
    }
}
