package net.openvoxel.engine.ui;

import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.model.BlockModel;
import net.openvoxel.engine.world.block.Block;

public final class BlockIconRenderer {
    private static final float COS30 = 0.8660254f;
    private static final float SIN30 = 0.5f;
    private static final float[] FACE_SHADE = {1.0f, 0.5f, 0.6f, 0.6f, 0.8f, 0.8f};
    private static final float INTERIOR_SHADE = 0.72f;

    private BlockIconRenderer() {}

    public static boolean drawBlockIcon(Block type, float cx, float cy, float size) {
        long state = BlockState.make(type.getId());
        BlockModel model = type.model(state);
        if (model == null) return false;
        float[][] quads = model.quads;
        Texture[] quadTextures = model.textures;
        if (quads.length == 0) return false;

        Integer[] order = new Integer[quads.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b2) -> Float.compare(nearness(quads[a]), nearness(quads[b2])));

        float s = size / 2f;
        float yMax = (float) model.bounds.maxY;
        float fit = yMax > 1f ? 1f / yMax : 1f;
        float shift = (yMax - 1f) * fit * 0.5f;
        int[] cornerIdx = {0, 1, 2, 5};
        float[] px = new float[4], py = new float[4], pu = new float[4], pv = new float[4];

        for (int qi : order) {
            float[] q = quads[qi];
            Texture tex = (quadTextures != null && qi < quadTextures.length) ? quadTextures[qi]
                        : type.getTextureForFace(qi < 6 ? qi : 2);
            if (tex == null) tex = type.getTextureForFace(0);
            if (tex == null) continue;
            int face = model.quadFaces.length > qi ? model.quadFaces[qi] : -1;
            float shade = (face >= 0 && face < FACE_SHADE.length)
                    ? FACE_SHADE[face] : INTERIOR_SHADE;
            for (int c = 0; c < 4; c++) {
                int src = cornerIdx[c] * 5;
                float x = q[src], y = q[src + 1], z = q[src + 2];
                px[c] = cx + (z - x) * COS30 * s * fit;
                py[c] = cy + (((2f - x - z) * SIN30 - y) * fit + shift) * s;
                pu[c] = q[src + 3];
                pv[c] = q[src + 4];
            }
            if (tex instanceof net.openvoxel.engine.rendering.AnimatedTexture) {
                int frames = Math.max(1, ((net.openvoxel.engine.rendering.AnimatedTexture) tex).frameCount());
                if (frames > 1) {
                    for (int c = 0; c < 4; c++) pv[c] = 1f - (1f - pv[c]) / frames;
                }
            }
            GLUIRenderer.drawTexturedQuad(tex,
                px[0], py[0], px[1], py[1], px[2], py[2], px[3], py[3],
                pu[0], pv[0], pu[1], pv[1], pu[2], pv[2], pu[3], pv[3],
                shade);
        }
        return true;
    }

    private static float nearness(float[] q) {
        float sum = 0;
        for (int i = 0; i < 6; i++) {
            sum += q[i * 5 + 1] - q[i * 5] - q[i * 5 + 2];
        }
        return sum;
    }
}
