package net.openvoxel.engine.ui;

import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;
import net.openvoxel.engine.world.block.model.BlockModel;

/**
 * MC-style isometric 3D block icons for the 2D UI pass. Takes the block's
 * real shape quads (cube, slab, stairs, custom model) and projects them
 * with a fixed isometric transform (viewer at +X/+Y/+Z), drawing back-to-
 * front with per-face directional shading. Replaces the old flat side-
 * texture icons, which made stairs/slabs indistinguishable from cubes.
 */
public final class BlockIconRenderer {
    private static final float COS30 = 0.8660254f;
    private static final float SIN30 = 0.5f;

    // Directional shading per face index (0=top, 1=bottom, 2/3=-X/+X, 4/5=-Z/+Z).
    // The view looks from the north-west (see below): the -Z face lands on the
    // left of the icon, -X on the right — MC icons shade left brighter.
    private static final float[] FACE_SHADE = {1.0f, 0.5f, 0.6f, 0.6f, 0.8f, 0.8f};
    private static final float INTERIOR_SHADE = 0.72f;

    private BlockIconRenderer() {}

    /**
     * @param cx, cy center of the icon area in UI pixels
     * @param size   icon bounding size (fits both width and height)
     * @return false when the block has no drawable geometry (caller falls
     *         back to the name label)
     */
    public static boolean drawBlockIcon(BlockType type, float cx, float cy, float size) {
        long state = BlockState.make(type.getId());
        BlockModel model = type.getModel(state);
        float[][] quads;
        Texture[] quadTextures = null;
        if (model != null) {
            quads = model.quads;
            quadTextures = model.textures;
        } else {
            quads = type.getShape().quads(state);
        }
        if (quads.length == 0) return false;

        // Painter's order: far corner first, near corner last. The iso view
        // looks from (-X, +Y, -Z) — MC's item-icon orientation, so directional
        // blocks (stair fronts, pumpkin faces) face the viewer. Nearness is
        // (y - x - z): the far corner is (+X, -Y, +Z), the near corner
        // (-X, +Y, -Z). Draw ascending so top/near faces paint last.
        Integer[] order = new Integer[quads.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b2) -> Float.compare(nearness(quads[a]), nearness(quads[b2])));

        float s = size / 2f;
        // Quad layout: 6-vertex tri-strip (c0,c1,c2, c0,c2,c3) -> corners at 0,1,2,5.
        int[] cornerIdx = {0, 1, 2, 5};
        float[] px = new float[4], py = new float[4], pu = new float[4], pv = new float[4];

        for (int qi : order) {
            float[] q = quads[qi];
            Texture tex = (quadTextures != null && qi < quadTextures.length) ? quadTextures[qi]
                        : type.getTextureForFace(qi < 6 ? qi : 2);
            if (tex == null) tex = type.getTextureForFace(0);
            if (tex == null) continue;
            float shade = qi < FACE_SHADE.length ? FACE_SHADE[qi] : INTERIOR_SHADE;
            for (int c = 0; c < 4; c++) {
                int src = cornerIdx[c] * 5;
                float x = q[src], y = q[src + 1], z = q[src + 2];
                // Rotate 180° about Y through the block center ((x,z) -> (1-x,1-z)
                // folded into the projection): shows the -Z/-X faces instead of
                // +Z/+X. UVs stay attached to their quads, so face textures keep
                // their orientation.
                px[c] = cx + (z - x) * COS30 * s;
                py[c] = cy + ((2f - x - z) * SIN30 - y) * s;
                pu[c] = q[src + 3];
                pv[c] = q[src + 4];
            }
            GLUIRenderer.drawTexturedQuad(tex,
                px[0], py[0], px[1], py[1], px[2], py[2], px[3], py[3],
                pu[0], pv[0], pu[1], pv[1], pu[2], pv[2], pu[3], pv[3],
                shade);
        }
        return true;
    }

    /** Average (y - x - z) — proximity to the iso viewer at (-X, +Y, -Z);
     *  larger means closer (drawn later). */
    private static float nearness(float[] q) {
        float sum = 0;
        for (int i = 0; i < 6; i++) {
            sum += q[i * 5 + 1] - q[i * 5] - q[i * 5 + 2];
        }
        return sum;
    }
}
