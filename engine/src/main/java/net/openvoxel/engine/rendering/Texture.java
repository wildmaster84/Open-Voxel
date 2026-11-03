package net.openvoxel.engine.rendering;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.stb.STBImage;

import java.io.InputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Path;

/**
 * Texture with LAZY GL upload. The constructor only decodes pixels (STB,
 * no GL) so instances can be created on ANY thread — the BlockType enum,
 * for example, is class-initialized by whichever thread touches it first,
 * including the (context-less) server thread. The GL texture id is
 * allocated at first bind(), which only the render thread does.
 */
public class Texture {
    /** Conservative desktop GL max texture dimension. Can't query
     *  GL_MAX_TEXTURE_SIZE here -- decode runs off the GL thread. */
    private static final int MAX_TEXTURE_DIM = 16384;

    protected long id;
    protected int width;
    protected int height;
    protected final String filepath;

    /** Decoded RGBA pixels, held until first upload. Null after upload. */
    protected ByteBuffer pendingPixels;
    /** Byte offset into pendingPixels where the kept region starts (texture
     *  size cap). The stbi buffer itself stays at position 0 so it can
     *  always be freed by its true base address. */
    protected int pendingPixelOffset;

    /** Set -Dopenvoxel.headless=true to skip GL/image loading (tests/tools). */
    private static final boolean HEADLESS = Boolean.getBoolean("openvoxel.headless");

    /** Server-pushed asset cache root (v14). When set, file paths resolve
     *  from here before falling back to classpath resources. */
    private static volatile java.io.File assetCacheRoot;
    /** Handle of the most recently bound texture (batched UI draws that
     *  rely on the caller having bound first). */
    public static volatile long lastBound;

    // ---- texture-array layer support (chunk-shader batching) ----
    /** Base layer in the shared block texture array; -1 = not layered. */
    private int arrayLayer = -1;
    /** Number of layers this texture occupies (1 for static, frame count
     *  for animated strips — one layer per frame). */
    private int arrayLayerCount = 1;
    /** True when decoded pixels haven't been pushed into the array yet
     *  (first use, or after reload()). Render thread clears it. */
    protected boolean arrayLayerDirty;

    public static void setAssetCacheRoot(java.io.File dir) { assetCacheRoot = dir; }
    public static java.io.File assetCacheRoot() { return assetCacheRoot; }

    /**
     * Assigns this texture contiguous layers in the shared block texture
     * array. Static tiles take 1 layer; animated strips take one layer per
     * frame (the chunk shader picks the frame by adding uFrameOffset to the
     * vertex layer). Must be called before the texture is used on chunk
     * faces. Any thread (only allocates an index).
     */
    public void initArrayLayers(int layerCount) {
        if (arrayLayer >= 0) return; // already assigned
        this.arrayLayerCount = Math.max(1, layerCount);
        this.arrayLayer = BlockTextureArray.allocateLayers(this, this.arrayLayerCount);
        this.arrayLayerDirty = true;
    }

    public boolean hasArrayLayer() { return arrayLayer >= 0; }

    /** Base layer index for chunk-face vertices (the frame offset is added
     *  in the shader for animated textures). */
    public int arrayLayerIndex() { return arrayLayer; }

    /**
     * Batch key for the mesher: all static layered textures merge into one
     * draw per chunk via the shared sentinel. Animated layered textures key
     * to themselves — their per-frame layer offset is a per-batch uniform.
     */
    public Texture batchKey() {
        if (arrayLayer < 0 || this instanceof AnimatedTexture) return this;
        return BlockTextureArray.ARRAY;
    }

    /**
     * Pushes decoded pixels into the shared array. Render thread only.
     * Pixels are already GL bottom-up (stbi flip-on-load), so a static tile
     * uploads verbatim and an animated frame f is rows [f*16, f*16+16) of
     * the flipped strip — byte-identical to what the old V-scroll sampled.
     */
    void uploadArrayLayers() {
        if (arrayLayer < 0 || !arrayLayerDirty) return;
        if (pendingPixels == null) redecodeForArray(); // consumed by a 2D bind first
        if (pendingPixels == null) return;
        long array = BlockTextureArray.handle();
        if (array == 0) return;
        int tileBytes = BlockTextureArray.TILE * BlockTextureArray.TILE * 4;
        if (width == BlockTextureArray.TILE && height == BlockTextureArray.TILE) {
            // Static tile: whole buffer, one layer.
            ByteBuffer view = pendingPixels;
            if (pendingPixelOffset > 0) {
                view = pendingPixels.duplicate();
                view.position(pendingPixelOffset);
            }
            net.openvoxel.engine.gfx.Gfx.get().uploadTextureArrayLayer(
                    array, arrayLayer, view, width, height);
        } else {
            // Only 16x16 tiles fit the shared array; anything else must not
            // be registered here (AnimatedTexture keeps its own native-size
            // array — see AnimatedTexture.uploadArrayLayers).
            System.err.println("[texture] non-16x16 texture in the shared block"
                    + " array cannot upload: " + filepath + " " + width + "x" + height);
        }
        arrayLayerDirty = false;
    }

    /** Re-decodes pixels from disk for array (re)upload after they were
     *  consumed by a 2D upload or freed. Frees any stale buffer first. */
    protected void redecodeForArray() {
        if (pendingPixels != null) {
            STBImage.stbi_image_free(pendingPixels);
            pendingPixels = null;
        }
        pendingPixelOffset = 0;
        decode();
    }

    public Texture(String filepath) {
        this.filepath = filepath;
        if (HEADLESS) { id = 0; width = 16; height = 16; return; }
        decode();
    }

    /** Sentinel/batch-key constructor: no path, no decode. */
    protected Texture() {
        this.filepath = "<array>";
    }

    /** Texture from raw PNG bytes (downloaded skins). */
    public Texture(byte[] png) {
        this.filepath = "<bytes>";
        if (HEADLESS) { id = 0; width = 16; height = 16; return; }
        decodeFromBytes(png);
    }

    /**
     * Loads a texture, wrapping it in AnimatedTexture when the image is a
     * vertical strip of square frames (MC animated-texture convention).
     * Probes the PNG header only — no double upload.
     */
    public static Texture loadAuto(String filepath) {
        if (!HEADLESS) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer w = stack.mallocInt(1);
                IntBuffer h = stack.mallocInt(1);
                IntBuffer c = stack.mallocInt(1);
                if (STBImage.stbi_info(Path.of("./", filepath).toString(), w, h, c)) {
                    int iw = w.get(0), ih = h.get(0);
                    // Heuristic: a vertical strip (height an exact multiple of
                    // width) is an animation atlas, like MC. Genuinely-tall
                    // static textures would misfire here — the frame cap keeps
                    // obviously-not-animated sizes static.
                    if (iw > 0 && ih > iw && ih % iw == 0) {
                        if (ih / iw <= 32) {
                            AnimatedTexture t = new AnimatedTexture(filepath, 0.2f);
                            t.initArrayLayers(t.frameCount()); // chunk batching
                            return t;
                        }
                    }
                }
            }
        }
        Texture t = new Texture(filepath);
        if (t.getWidth() == BlockTextureArray.TILE && t.getHeight() == BlockTextureArray.TILE) {
            t.initArrayLayers(1); // chunk batching
        } else {
            System.err.println("[texture] non-16x16 texture cannot join the"
                    + " texture array (renders wrong on chunk faces): " + filepath
                    + " " + t.getWidth() + "x" + t.getHeight());
        }
        return t;
    }

    /** Decodes pixels without touching GL. Safe on any thread. */
    private void decode() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            IntBuffer channels = stack.mallocInt(1);
            STBImage.stbi_set_flip_vertically_on_load(true);
            // Load from texture folder, then classpath (jar), then dev-disk.
            ByteBuffer image = STBImage.stbi_load(Path.of("./", filepath).toString(), w, h, channels, 4);
            if (image == null) image = loadImageFromResource(filepath, w, h, channels);
            if (image == null) image = STBImage.stbi_load(Path.of("./src/main", filepath).toString(), w, h, channels, 4);
            if (image == null) throw new RuntimeException("Failed to load texture: " + filepath);
            width = w.get();
            height = h.get();
            pendingPixels = image;
            capToMaxTextureSize();
            computeAverageColor();
        }
    }

    /** Average RGB of the opaque pixels, 0xRRGGBB (particle tints, icons).
     *  Computed once at decode; absolute buffer reads only — moving the
     *  stbi buffer's position corrupts the free (see capToMaxTextureSize). */
    private int avgColor = 0x808080;

    private void computeAverageColor() {
        if (pendingPixels == null || width <= 0 || height <= 0) return;
        long rs = 0, gs = 0, bs = 0, n = 0;
        int pixels = width * height;
        for (int i = 0; i < pixels; i++) {
            int off = pendingPixelOffset + i * 4;
            if ((pendingPixels.get(off + 3) & 0xFF) <= 127) continue;
            rs += pendingPixels.get(off) & 0xFF;
            gs += pendingPixels.get(off + 1) & 0xFF;
            bs += pendingPixels.get(off + 2) & 0xFF;
            n++;
        }
        if (n > 0) avgColor = (int) (((rs / n) << 16) | ((gs / n) << 8) | (bs / n));
    }

    public int averageColor() { return avgColor; }

    /** Crops textures taller than the GL size limit instead of letting
     *  glTexImage2D fail silently (which renders solid black). Animation
     *  strips are cropped to a whole number of frames. stbi decodes
     *  vertically flipped, so the file's FIRST frames live at the tail of
     *  the buffer -- keep the tail by recording a byte offset into it.
     *  The buffer's position must NEVER move off 0: LWJGL's stbi_image_free
     *  frees (base + position), so a moved position frees a mid-buffer
     *  pointer -- heap corruption in production, DebugAllocator abort in
     *  debug builds. upload() reads through a positioned VIEW instead. */
    private void capToMaxTextureSize() {
        if (width <= 0 || height <= MAX_TEXTURE_DIM || pendingPixels == null) return;
        int frames = height % width == 0 ? MAX_TEXTURE_DIM / width : 0;
        int newHeight = frames > 0 ? frames * width : MAX_TEXTURE_DIM;
        long total = (long) width * height * 4L;
        long keep = (long) width * newHeight * 4L;
        pendingPixelOffset = (int) (total - keep);
        System.out.println("[texture] " + filepath + " is " + width + "x" + height
                + ", over the " + MAX_TEXTURE_DIM + "px GL limit; using "
                + (frames > 0 ? frames + " of " + (height / width) + " frames"
                              : "first " + newHeight + " rows"));
        height = newHeight;
    }

    /** Decodes pixels from a byte array without touching GL. */
    private void decodeFromBytes(byte[] png) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            IntBuffer channels = stack.mallocInt(1);
            STBImage.stbi_set_flip_vertically_on_load(true);
            ByteBuffer src = MemoryUtil.memAlloc(png.length).put(png).flip();
            ByteBuffer image = STBImage.stbi_load_from_memory(src, w, h, channels, 4);
            MemoryUtil.memFree(src);
            if (image == null) throw new RuntimeException("bad skin PNG bytes");
            width = w.get();
            height = h.get();
            pendingPixels = image;
        }
    }

    /** Uploads decoded RGBA pixels to a fresh GL texture. RENDER THREAD ONLY. */
    private void upload(ByteBuffer image) {
        ByteBuffer view = image;
        if (pendingPixelOffset > 0) {
            view = image.duplicate(); // shares memory, independent position
            view.position(pendingPixelOffset);
            pendingPixelOffset = 0;
        }
        id = net.openvoxel.engine.gfx.Gfx.get()
                .createTextureRGBA(width, height, view, true);
        STBImage.stbi_image_free(image); // position-0 original: valid base pointer
    }

    /**
     * Recreates the GL texture after cleanup() (e.g. renderer teardown on
     * world exit). No-op if the texture is still live.
     */
    public void reload() {
        if (HEADLESS || id != 0) return;
        // Array-layered block textures are never 2D-bound, so id stays 0
        // and the old guard re-decoded them on EVERY world enter even while
        // their decoded pixels were still pending and valid — the join hitch:
        // ~104 block files plus every animated strip, re-read + re-uploaded
        // for nothing. Early-return while the pixels are still around:
        // cleanup() frees pendingPixels, so genuine post-teardown reloads
        // still fall through and re-decode.
        if (pendingPixels != null) return;
        arrayLayerDirty = true; // re-decoded pixels must re-enter the array
        decode(); // upload happens on next bind()
        // Actual upload happens on next bind().
    }

    private ByteBuffer loadImageFromResource(String resourcePath, IntBuffer w, IntBuffer h, IntBuffer channels) {
        try {
            // Absolute filesystem paths (e.g. builder-imported images):
            // load the file directly, before any cache/classpath lookup.
            java.io.File abs = new java.io.File(resourcePath);
            if (abs.isAbsolute() && abs.isFile()) {
                try (InputStream fs = new java.io.FileInputStream(abs)) {
                    ByteBuffer buffer = readStreamToByteBuffer(fs, 8192);
                    ByteBuffer image = STBImage.stbi_load_from_memory(buffer, w, h, channels, 4);
                    java.lang.ref.Reference.reachabilityFence(buffer);
                    if (image != null) return image;
                }
            }
            // Remove leading "./src/main" if present
            String res = resourcePath.replaceFirst("^\\.\\/src\\/main\\/?", "");
            // Server-pushed assets (v14: plugin item textures/models)
            // resolve from the disk cache before the classpath.
            java.io.File cacheRoot = assetCacheRoot;
            if (cacheRoot != null) {
                java.io.File cached = new java.io.File(cacheRoot,
                        res.replace('/', java.io.File.separatorChar));
                if (cached.isFile()) {
                    try (InputStream fs = new java.io.FileInputStream(cached)) {
                        ByteBuffer buffer = readStreamToByteBuffer(fs, 8192);
                        ByteBuffer image = STBImage.stbi_load_from_memory(buffer, w, h, channels, 4);
                        java.lang.ref.Reference.reachabilityFence(buffer);
                        if (image != null) return image;
                    }
                }
            }
            // Try both with and without leading slash
            InputStream stream = Texture.class.getClassLoader().getResourceAsStream(res);
            if (stream == null) {
                stream = Texture.class.getClassLoader().getResourceAsStream("/" + res);
            }
            if (stream == null) return null;

            // Read stream into ByteBuffer
            ByteBuffer buffer = readStreamToByteBuffer(stream, 8192);
            ByteBuffer image = STBImage.stbi_load_from_memory(buffer, w, h, channels, 4);
            // Keep the source buffer alive THROUGH the native call: without
            // this fence the JIT may treat it as dead once its address is
            // extracted, the GC cleaner can free the direct memory mid-decode
            // (large buffers decommit instantly), and stb reads freed pages.
            java.lang.ref.Reference.reachabilityFence(buffer);
            return image;
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        }
    }

    // Utility: read InputStream fully into direct ByteBuffer
    private static ByteBuffer readStreamToByteBuffer(InputStream stream, int bufferSize) throws IOException {
        byte[] data = stream.readAllBytes();
        ByteBuffer buffer = ByteBuffer.allocateDirect(data.length);
        buffer.put(data);
        buffer.flip();
        return buffer;
    }

    public void bind() {
        if (id == 0 && pendingPixels != null) {
            upload(pendingPixels);
            pendingPixels = null;
        }
        net.openvoxel.engine.gfx.Gfx.get().bindTexture(id, 0);
        lastBound = id;
    }

    /** Backend texture handle, for batched UI draws. */
    public long handle() { return id; }

    public int getWidth() { return width; }
    public int getHeight() { return height; }

    public void cleanup() {
        if (id != 0) {
            net.openvoxel.engine.gfx.Gfx.get().deleteTexture(id);
            id = 0;
        }
        // Never-bound or reloaded textures may still hold decoded pixels —
        // free them so cleanup can't leak native memory.
        if (pendingPixels != null) {
            STBImage.stbi_image_free(pendingPixels);
            pendingPixels = null;
        }
    }
}
