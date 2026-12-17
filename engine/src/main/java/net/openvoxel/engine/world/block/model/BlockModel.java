package net.openvoxel.engine.world.block.model;

import net.openvoxel.engine.physics.PhysicsEngine.AABB;
import net.openvoxel.engine.rendering.FaceRenderer;
import net.openvoxel.engine.rendering.Texture;

import java.util.ArrayList;
import java.util.List;

public final class BlockModel {
    public final float[][] quads;
    public final List<AABB> collisionBoxes;
    public final Texture[] textures;
    public final int[] quadFaces;
    public final boolean noCull;
    public final AABB bounds;
    public final boolean fullCube;

    public BlockModel(float[][] quads, List<AABB> collisionBoxes, Texture[] textures, boolean noCull, AABB bounds) {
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
            double nx0 = -z1, nx1 = -z0;
            z0 = x0; z1 = x1;
            x0 = nx0; x1 = nx1;
        }
        double y0 = flipY ? 1 - b.maxY : b.minY;
        double y1 = flipY ? 1 - b.minY : b.maxY;
        return new AABB(x0 + 0.5, y0, z0 + 0.5, x1 + 0.5, y1, z1 + 0.5);
    }
}
