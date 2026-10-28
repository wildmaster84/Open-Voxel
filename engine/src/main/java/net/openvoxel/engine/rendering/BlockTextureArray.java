package net.openvoxel.engine.rendering;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The shared GL_TEXTURE_2D_ARRAY that holds every block-face texture, one
 * 16x16 layer each (animated strips get one layer per frame). This is what
 * lets the mesher merge a chunk's static faces into a single draw call: the
 * batch key is the ARRAY sentinel below, and the per-vertex layer index
 * replaces the per-batch texture bind.
 *
 * NOT a texture atlas: no UV repacking (UVs stay 0..1 per tile), no pixel
 * surgery, and a server-pushed asset swap just re-uploads that texture's
 * layer(s) — meshes stay valid because layer indices never change.
 */
public final class BlockTextureArray {

    public static final int TILE = 16;
    /** 512 layers x 1KB = 512KB of VRAM; ~30 static tiles + animation frames
     *  today, so this leaves room for a decade of content. */
    public static final int MAX_LAYERS = 512;

    private static long handle;
    private static int nextLayer;
    private static final List<Texture> registered = new CopyOnWriteArrayList<>();
    /** Animated strips (liquids): own native-size arrays, not the shared
     *  16x16 one — tracked separately so ensureReady uploads them too. */
    private static final List<AnimatedTexture> animated = new CopyOnWriteArrayList<>();

    /**
     * Batch key + bind target for all static layered faces. An anonymous
     * Texture so existing Batch/Texture plumbing carries it unchanged; its
     * bind() binds the array instead of any single 2D texture.
     */
    public static final Texture ARRAY = new Texture() {
        @Override
        public void bind() {
            net.openvoxel.engine.gfx.Gfx.get().bindTextureArray(handle, 0);
        }
    };

    private BlockTextureArray() {}

    /** Allocates contiguous layers; any thread (index math only). */
    static int allocateLayers(Texture owner, int count) {
        if (nextLayer + count > MAX_LAYERS) {
            System.err.println("[BlockTextureArray] layer budget exhausted ("
                    + nextLayer + "+" + count + " > " + MAX_LAYERS + ") — "
                    + owner + " falls back to standalone batches");
            return -1;
        }
        registered.add(owner);
        int base = nextLayer;
        nextLayer += count;
        return base;
    }

    /** Registers an AnimatedTexture for render-thread array creation. */
    static void registerAnimated(AnimatedTexture t) {
        animated.add(t);
    }

    static long handle() { return handle; }

    /**
     * Render thread, once per frame from Renderer.render(): creates the
     * array on first use and pushes any dirty layers. Cheap when idle
     * (one handle check + a dirty scan over registered textures).
     */
    public static void ensureReady() {
        net.openvoxel.engine.gfx.Gfx gfx;
        try {
            gfx = net.openvoxel.engine.gfx.Gfx.get();
        } catch (IllegalStateException e) {
            return; // headless / pre-boot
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
