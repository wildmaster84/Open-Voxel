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
