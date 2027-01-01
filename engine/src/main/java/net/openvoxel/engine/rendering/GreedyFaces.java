package net.openvoxel.engine.rendering;

import java.util.Arrays;
import java.util.IdentityHashMap;

/** Per-worker 16x16x16 surface masks, merged only when texture/lighting
 * exactly match. The canonical face geometry is the block-model loader's
 * outward-wound cube quad. Nonstandard UVs/models never enter the masks. */
final class GreedyFaces {
    static final int SIZE = 16;
    static final int PLANES = 6 * SIZE;
    // Edge bits are in increasing world-coordinate surface U/V axes,
    // independent of the orientation of the face's texture.
    static final int U_MIN = 1, U_MAX = 2, V_MIN = 4, V_MAX = 8;
    static final int EDGE_SHIFT = 27;
    private static final int BASE_MASK = (1 << EDGE_SHIFT) - 1;
    static int edges(int key) { return key >>> EDGE_SHIFT; }
    // Left and back face textures reverse U; top reverses V.
    // These swaps are their own inverse.
    static int textureEdges(int face, int mask) {
        if (face == 2 || face == 5)
            mask = (mask & 12) | ((mask & 1) << 1) | ((mask & 2) >>> 1);
        if (face == 0)
            mask = (mask & 3) | ((mask & 4) << 1) | ((mask & 8) >>> 1);
        return mask;
    }
    private final int[] mask = new int[PLANES * SIZE * SIZE];
    private final boolean[] used = new boolean[PLANES];
    private final IdentityHashMap<float[], Integer> matches = new IdentityHashMap<>();
    private static final float[][] TEMPLATES = {
        quad(new float[][]{{0,1,0},{1,1,0},{1,1,1},{0,1,1}}, true),
        quad(new float[][]{{0,0,1},{1,0,1},{1,0,0},{0,0,0}}, true),
        quad(new float[][]{{0,0,1},{0,0,0},{0,1,0},{0,1,1}}, false),
        quad(new float[][]{{1,0,0},{1,0,1},{1,1,1},{1,1,0}}, false),
        quad(new float[][]{{0,0,0},{1,0,0},{1,1,0},{0,1,0}}, false),
        quad(new float[][]{{1,0,1},{0,0,1},{0,1,1},{1,1,1}}, false)
    };
    private static float[] quad(float[][] corners, boolean horizontal) {
        float[] q = new float[30];
        int[] order = {0,3,2,0,2,1}; // reversed by BlockModelLoader
        for (int i = 0; i < 6; i++) {
            int c = order[i], p = i * 5;
            System.arraycopy(corners[c], 0, q, p, 3);
            q[p + 3] = c == 1 || c == 2 ? 1f : 0f;
            q[p + 4] = (c < 2) == horizontal ? 1f : 0f;
        }
        return q;
    }

    static float[] template(int face) { return TEMPLATES[face]; }

    void reset() {
        // Also recover cleanly from an interrupted/failed mesh build.
        Arrays.fill(mask, 0);
        Arrays.fill(used, false);
        matches.clear();
    }
    boolean canonical(float[] quad, int face) {
        Integer bits = matches.get(quad);
        if (bits == null) {
            int m = 0;
            for (int i = 0; i < 6; i++) if (Arrays.equals(quad, TEMPLATES[i])) m |= 1 << i;
            bits = m;
            matches.put(quad, bits);
        }
        return (bits & (1 << face)) != 0;
    }
    /** Materials are represented by texture-array layer, not block ID;
     * light values and AO must match exactly across every unit face. */
    static int key(int layer, int ao, int sky, int block) {
        return layer + 1 | ao << 10 | sky << 18 | block << 22;
    }

    boolean put(int face, int x, int y, int z, int key) {
        int plane = face < 2 ? y : face < 4 ? x : z;
        int u = face < 2 || face >= 4 ? x : z;
        int v = face < 2 ? z : y;
        int p = face * SIZE + plane;
        int i = p * 256 + v * 16 + u;
        // Duplicate coplanar surfaces are not normal cubes; preserve them.
        if (mask[i] != 0) return false;
        mask[i] = key;
        used[p] = true;
        return true;
    }

    @FunctionalInterface
    interface Emitter { void emit(int face, int plane, int u, int v, int width, int height, int key); }

    void flush(Emitter emitter) {
        for (int p = 0; p < PLANES; p++) {
            if (!used[p]) continue;
            used[p] = false;
            int base = p * 256;
            for (int v = 0; v < 16; v++) for (int u = 0; u < 16; u++) {
                int at = base + v * 16 + u;
                int key = mask[at];
                if (key == 0) continue;
                int material = key & BASE_MASK;
                int e = edges(key);
                int left = e & U_MIN, right = e & U_MAX;
                int bottom = e & V_MIN, top = e & V_MAX;
                // Grow through coplanar interior edges only. The outer
                // edge flags must be uniform along the entire rectangle side.
                int width = 1;
                while (u + width < 16 && right == 0) {
                    int next = mask[at + width];
                    int ne = edges(next);
                    if ((next & BASE_MASK) != material || (ne & U_MIN) != 0
                            || (ne & (V_MIN | V_MAX)) != (bottom | top)) break;
                    right = ne & U_MAX;
                    width++;
                }
                int height = 1;
                rows: while (v + height < 16 && top == 0) {
                    int row = at + height * 16;
                    int nextTop = edges(mask[row]) & V_MAX;
                    for (int du = 0; du < width; du++) {
                        int next = mask[row + du];
                        int expected = nextTop | (du == 0 ? left : 0)
                                | (du == width - 1 ? right : 0);
                        if ((next & BASE_MASK) != material || edges(next) != expected)
                            break rows;
                    }
                    top = nextTop;
                    height++;
                }
                key = material | ((left | right | bottom | top) << EDGE_SHIFT);
                for (int dv = 0; dv < height; dv++)
                    Arrays.fill(mask, at + dv * 16, at + dv * 16 + width, 0);
                emitter.emit(p >>> 4, p & 15, u, v, width, height, key);
            }
        }
    }
}
