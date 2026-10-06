package engine.rendering;

import org.lwjgl.opengl.GL30;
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
    protected int id;
    protected int width;
    protected int height;
    protected final String filepath;

    /** Decoded RGBA pixels, held until first upload. Null after upload. */
    private ByteBuffer pendingPixels;

    /** Set -Dopenvoxel.headless=true to skip GL/image loading (tests/tools). */
    private static final boolean HEADLESS = Boolean.getBoolean("openvoxel.headless");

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
        }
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
        id = GL30.glGenTextures();
        GL30.glBindTexture(GL30.GL_TEXTURE_2D, id);
        GL30.glTexImage2D(GL30.GL_TEXTURE_2D, 0, GL30.GL_RGBA, width, height, 0,
                GL30.GL_RGBA, GL30.GL_UNSIGNED_BYTE, image);
        GL30.glTexParameteri(GL30.GL_TEXTURE_2D, GL30.GL_TEXTURE_MIN_FILTER, GL30.GL_NEAREST);
        GL30.glTexParameteri(GL30.GL_TEXTURE_2D, GL30.GL_TEXTURE_MAG_FILTER, GL30.GL_NEAREST);
        STBImage.stbi_image_free(image);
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
            // Remove leading "./src/main" if present
            String res = resourcePath.replaceFirst("^\\.\\/src\\/main\\/?", "");
            // Try both with and without leading slash
            InputStream stream = Texture.class.getClassLoader().getResourceAsStream(res);
            if (stream == null) {
                stream = Texture.class.getClassLoader().getResourceAsStream("/" + res);
            }
            if (stream == null) return null;

            // Read stream into ByteBuffer
            ByteBuffer buffer = readStreamToByteBuffer(stream, 8192);
            return STBImage.stbi_load_from_memory(buffer, w, h, channels, 4);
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
        GL30.glBindTexture(GL30.GL_TEXTURE_2D, id);
    }

    public int getWidth() { return width; }
    public int getHeight() { return height; }

    public void cleanup() {
        if (id != 0) {
            GL30.glDeleteTextures(id);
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
