package engine.rendering;

import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.stb.STBImage;

import java.io.InputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Path;

public class Texture {
    protected int id;
    protected int width;
    protected int height;
    protected final String filepath;

    /** Set -Dopenvoxel.headless=true to skip GL/image loading (tests/tools). */
    private static final boolean HEADLESS = Boolean.getBoolean("openvoxel.headless");

    public Texture(String filepath) {
        this.filepath = filepath;
        if (HEADLESS) { id = 0; width = 16; height = 16; return; }
        load();
    }

    /** (Re)loads pixels and uploads to a fresh GL texture id. */
    private void load() {
        ByteBuffer image = null;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            IntBuffer channels = stack.mallocInt(1);

            STBImage.stbi_set_flip_vertically_on_load(true);

            // Load from texture folder
            image = STBImage.stbi_load(Path.of("./", filepath).toString(), w, h, channels, 4);
            if (image == null) {
            // Try loading from classpath (inside jar)
	            image = loadImageFromResource(filepath, w, h, channels);
	            if (image == null) {
	                // Fallback to disk (for dev convenience)
	                image = STBImage.stbi_load(Path.of("./src/main", filepath).toString(), w, h, channels, 4);
	                if (image == null) {
	                    // Also try debug.png from disk (for dev)
	                	image = STBImage.stbi_load(Path.of("./src/main", "resources/textures/debug.png").toString(), w, h, channels, 4);
	                    if (image == null) {
	                        // Also try debug.png from disk (for dev)
	                        image = STBImage.stbi_load(Path.of("./src/main", "textures/debug.png").toString(), w, h, channels, 4);
	                    }
	                }
	            }
            }
            if (image == null) {
            	throw new RuntimeException("Failed to load texture: " + filepath);
            }

            width = w.get();
            height = h.get();

            id = GL30.glGenTextures();
            GL30.glBindTexture(GL30.GL_TEXTURE_2D, id);

            GL30.glTexImage2D(GL30.GL_TEXTURE_2D, 0, GL30.GL_RGBA, width, height, 0,
            		GL30.GL_RGBA, GL30.GL_UNSIGNED_BYTE, image);

            GL30.glTexParameteri(GL30.GL_TEXTURE_2D, GL30.GL_TEXTURE_MIN_FILTER, GL30.GL_NEAREST);
            GL30.glTexParameteri(GL30.GL_TEXTURE_2D, GL30.GL_TEXTURE_MAG_FILTER, GL30.GL_NEAREST);

            STBImage.stbi_image_free(image);
        }
    }

    /**
     * Recreates the GL texture after cleanup() (e.g. renderer teardown on
     * world exit). No-op if the texture is still live.
     */
    public void reload() {
        if (HEADLESS || id != 0) return;
        load();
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
    	GL30.glBindTexture(GL30.GL_TEXTURE_2D, id);
    }

    public int getWidth() { return width; }
    public int getHeight() { return height; }

    public void cleanup() {
    	if (id != 0) GL30.glDeleteTextures(id);
    	id = 0;
    }
}
