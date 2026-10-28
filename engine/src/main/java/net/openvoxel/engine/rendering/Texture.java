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
    private ByteBuffer pendingPixels;
    /** Byte offset into pendingPixels where the kept region starts (texture
     *  size cap). The stbi buffer itself stays at position 0 so it can
     *  always be freed by its true base address. */
    private int pendingPixelOffset;

    /** Set -Dopenvoxel.headless=true to skip GL/image loading (tests/tools). */
    private static final boolean HEADLESS = Boolean.getBoolean("openvoxel.headless");

    /** Server-pushed asset cache root (v14). When set, file paths resolve
     *  from here before falling back to classpath resources. */
    private static volatile java.io.File assetCacheRoot;
    /** Handle of the most recently bound texture (batched UI draws that
     *  rely on the caller having bound first). */
    public static volatile long lastBound;

    public static void setAssetCacheRoot(java.io.File dir) { assetCacheRoot = dir; }
    public static java.io.File assetCacheRoot() { return assetCacheRoot; }

    public Texture(String filepath) {
        this.filepath = filepath;
        if (HEADLESS) { id = 0; width = 16; height = 16; return; }
        decode();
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
                            return new AnimatedTexture(filepath, 0.2f);
                        }
                    }
                }
            }
        }
        return new Texture(filepath);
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
        if (pendingPixels != null) {
            STBImage.stbi_image_free(pendingPixels); // stale pre-cleanup pixels
            pendingPixels = null;
        }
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
