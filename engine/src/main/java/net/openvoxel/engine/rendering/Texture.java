package net.openvoxel.engine.rendering;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.stb.STBImage;

import java.io.InputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Path;
import net.openvoxel.engine.world.block.Block;

public class Texture {
    private static final int MAX_TEXTURE_DIM = 16384;

    protected long id;
    protected int width;
    protected int height;
    protected final String filepath;
    protected ByteBuffer pendingPixels;
    protected int pendingPixelOffset;

    private static final boolean HEADLESS = Boolean.getBoolean("openvoxel.headless");
    private static volatile java.io.File assetCacheRoot;
    public static volatile long lastBound;
    private int arrayLayer = -1;
    private int arrayLayerCount = 1;
    protected boolean arrayLayerDirty;

    public static void setAssetCacheRoot(java.io.File dir) { assetCacheRoot = dir; }
    public static java.io.File assetCacheRoot() { return assetCacheRoot; }

    public void initArrayLayers(int layerCount) {
        if (arrayLayer >= 0) return; // already assigned
        this.arrayLayerCount = Math.max(1, layerCount);
        this.arrayLayer = BlockTextureArray.allocateLayers(this, this.arrayLayerCount);
        this.arrayLayerDirty = true;
    }

    public boolean hasArrayLayer() { return arrayLayer >= 0; }

    public int arrayLayerIndex() { return arrayLayer; }

    public Texture batchKey() {
        if (arrayLayer < 0 || this instanceof AnimatedTexture) return this;
        return BlockTextureArray.ARRAY;
    }

    void uploadArrayLayers() {
        if (arrayLayer < 0 || !arrayLayerDirty) return;
        if (pendingPixels == null) redecodeForArray();
        if (pendingPixels == null) return;
        long array = BlockTextureArray.handle();
        if (array == 0) return;
        int tileBytes = BlockTextureArray.TILE * BlockTextureArray.TILE * 4;
        if (width == BlockTextureArray.TILE && height == BlockTextureArray.TILE) {
            ByteBuffer view = pendingPixels;
            if (pendingPixelOffset > 0) {
                view = pendingPixels.duplicate();
                view.position(pendingPixelOffset);
            }
            net.openvoxel.engine.gfx.Gfx.get().uploadTextureArrayLayer(
                    array, arrayLayer, view, width, height);
        } else {
            System.err.println("[texture] non-16x16 texture in the shared block"
                    + " array cannot upload: " + filepath + " " + width + "x" + height);
        }
        arrayLayerDirty = false;
    }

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

    protected Texture() {
        this.filepath = "<array>";
    }

    public Texture(byte[] png) {
        this.filepath = "<bytes>";
        if (HEADLESS) { id = 0; width = 16; height = 16; return; }
        decodeFromBytes(png);
    }

    public static Texture loadAuto(String filepath) {
        if (!HEADLESS) {
            int[] dims = imageDimensions(filepath);
            if (dims != null) {
                int iw = dims[0], ih = dims[1];
                if (iw > 0 && ih > iw && ih % iw == 0 && ih / iw <= 32) {
                    AnimatedTexture t = new AnimatedTexture(filepath, 0.2f);
                    t.initArrayLayers(t.frameCount());
                    return t;
                }
            }
        }
        Texture t = new Texture(filepath);
        if (t.getWidth() == BlockTextureArray.TILE && t.getHeight() == BlockTextureArray.TILE) {
            t.initArrayLayers(1);
        } else {
            System.err.println("[texture] non-16x16 texture cannot join the"
                    + " texture array (renders wrong on chunk faces): " + filepath
                    + " " + t.getWidth() + "x" + t.getHeight());
        }
        return t;
    }

    private static int[] imageDimensions(String filepath) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            IntBuffer c = stack.mallocInt(1);
            if (STBImage.stbi_info(Path.of("./", filepath).toString(), w, h, c)) {
                return new int[]{w.get(0), h.get(0)};
            }
        }
        try {
            String res = filepath.replaceFirst("^\\.\\/src\\/main\\/?", "");
            InputStream in = Texture.class.getClassLoader().getResourceAsStream(res);
            if (in == null) in = Texture.class.getClassLoader().getResourceAsStream("/" + res);
            if (in == null) return null;
            try (InputStream s = in) {
                byte[] head = new byte[24];
                int n = 0;
                while (n < 24) {
                    int r = s.read(head, n, 24 - n);
                    if (r < 0) break;
                    n += r;
                }
                if (n < 24) return null;
                int iw = ((head[16] & 0xFF) << 24) | ((head[17] & 0xFF) << 16)
                        | ((head[18] & 0xFF) << 8) | (head[19] & 0xFF);
                int ih = ((head[20] & 0xFF) << 24) | ((head[21] & 0xFF) << 16)
                        | ((head[22] & 0xFF) << 8) | (head[23] & 0xFF);
                return new int[]{iw, ih};
            }
        } catch (IOException e) {
            return null;
        }
    }

    private void decode() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            IntBuffer channels = stack.mallocInt(1);
            STBImage.stbi_set_flip_vertically_on_load(true);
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

    private int avgColor = 0x808080;
    private boolean hasTransparency;
    private boolean hasSemiTransparency;

    /** True if any pixel of the texture is not fully opaque (alpha-tested block). */
    public boolean hasTransparency() { return hasTransparency; }

    /** True if any pixel is partially transparent (0 < alpha < 255) - needs blending. */
    public boolean hasSemiTransparency() { return hasSemiTransparency; }

    private void computeAverageColor() {
        if (pendingPixels == null || width <= 0 || height <= 0) return;
        long rs = 0, gs = 0, bs = 0, n = 0;
        int pixels = width * height;
        boolean alpha = false;
        boolean semi = false;
        for (int i = 0; i < pixels; i++) {
            int off = pendingPixelOffset + i * 4;
            int a = pendingPixels.get(off + 3) & 0xFF;
            if (a < 255) alpha = true;
            if (a > 0 && a < 255) semi = true;
            if (a <= 127) continue;
            rs += pendingPixels.get(off) & 0xFF;
            gs += pendingPixels.get(off + 1) & 0xFF;
            bs += pendingPixels.get(off + 2) & 0xFF;
            n++;
        }
        hasTransparency = alpha;
        hasSemiTransparency = semi;
        if (n > 0) avgColor = (int) (((rs / n) << 16) | ((gs / n) << 8) | (bs / n));
    }

    public int averageColor() { return avgColor; }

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

    private void upload(ByteBuffer image) {
        ByteBuffer view = image;
        if (pendingPixelOffset > 0) {
            view = image.duplicate();
            view.position(pendingPixelOffset);
            pendingPixelOffset = 0;
        }
        id = net.openvoxel.engine.gfx.Gfx.get()
                .createTextureRGBA(width, height, view, true);
        STBImage.stbi_image_free(image);
    }

    public void reload() {
        if (HEADLESS || id != 0) return;
        if (pendingPixels != null) return;
        arrayLayerDirty = true;
        decode();
    }

    private ByteBuffer loadImageFromResource(String resourcePath, IntBuffer w, IntBuffer h, IntBuffer channels) {
        try {
            java.io.File abs = new java.io.File(resourcePath);
            if (abs.isAbsolute() && abs.isFile()) {
                try (InputStream fs = new java.io.FileInputStream(abs)) {
                    ByteBuffer buffer = readStreamToByteBuffer(fs, 8192);
                    ByteBuffer image = STBImage.stbi_load_from_memory(buffer, w, h, channels, 4);
                    java.lang.ref.Reference.reachabilityFence(buffer);
                    if (image != null) return image;
                }
            }
            String res = resourcePath.replaceFirst("^\\.\\/src\\/main\\/?", "");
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
            InputStream stream = Texture.class.getClassLoader().getResourceAsStream(res);
            if (stream == null) {
                stream = Texture.class.getClassLoader().getResourceAsStream("/" + res);
            }
            if (stream == null) return null;

            ByteBuffer buffer = readStreamToByteBuffer(stream, 8192);
            ByteBuffer image = STBImage.stbi_load_from_memory(buffer, w, h, channels, 4);
            java.lang.ref.Reference.reachabilityFence(buffer);
            return image;
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        }
    }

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

    public long handle() { return id; }

    public int getWidth() { return width; }
    public int getHeight() { return height; }

    public void cleanup() {
        if (id != 0) {
            net.openvoxel.engine.gfx.Gfx.get().deleteTexture(id);
            id = 0;
        }
        if (pendingPixels != null) {
            STBImage.stbi_image_free(pendingPixels);
            pendingPixels = null;
        }
    }
}
