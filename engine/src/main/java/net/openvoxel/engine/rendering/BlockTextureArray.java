package net.openvoxel.engine.rendering;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public final class BlockTextureArray {

    public static final int TILE = 16;
    public static final int MAX_LAYERS = 512;

    private static long handle;
    private static int nextLayer;
    private static final List<Texture> registered = new CopyOnWriteArrayList<>();
    private static final List<AnimatedTexture> animated = new CopyOnWriteArrayList<>();

    public static final Texture ARRAY = new Texture() {
        @Override
        public void bind() {
            net.openvoxel.engine.gfx.Gfx.get().bindTextureArray(handle, 0);
        }
    };

    private BlockTextureArray() {}

    static int allocateLayers(Texture owner, int count) {
        if (nextLayer + count > MAX_LAYERS) {
            System.err.println("[BlockTextureArray] layer budget exhausted ("
                    + nextLayer + "+" + count + " > " + MAX_LAYERS + ") - "
                    + owner + " falls back to standalone batches");
            return -1;
        }
        registered.add(owner);
        int base = nextLayer;
        nextLayer += count;
        return base;
    }

    static void registerAnimated(AnimatedTexture t) {
        animated.add(t);
    }

    static long handle() { return handle; }

    public static void ensureReady() {
        net.openvoxel.engine.gfx.Gfx gfx;
        try {
            gfx = net.openvoxel.engine.gfx.Gfx.get();
        } catch (IllegalStateException e) {
            return;
        }
        if (handle == 0) {
            if (registered.isEmpty()) return;
            handle = gfx.createTextureArray(MAX_LAYERS, TILE, TILE);
            RenderStats.log("SHARED-ARRAY-CREATED layers=" + MAX_LAYERS
                    + " registered=" + registered.size());
        }
        for (Texture t : registered) t.uploadArrayLayers();
        for (AnimatedTexture t : animated) t.uploadArrayLayers();
    }
}
