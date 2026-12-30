package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.ui.GLUIRenderer;

import java.util.HashMap;
import java.util.Map;
import net.openvoxel.engine.world.block.Block;

/**
 * Static image stretched to the widget rect. Path resolves like block
 * textures: classpath (jar) first, then dev-disk fallbacks.
 */
public class Image extends Widget {

    /** Path -> shared Texture. Screens rebuild their widgets on every
     *  resize (Screen.onTick), which used to new a Texture per rebuild --
     *  redecoding the PNG and leaking the old GL id (Texture.cleanup is
     *  never called). Image paths are few, so a plain map is fine. */
    private static final Map<String, Texture> CACHE = new HashMap<>();

    private final Texture texture;

    public Image(float x, float y, float width, float height, String path) {
        super(x, y, width, height);
        this.texture = CACHE.computeIfAbsent(path, Texture::new);
    }

    /** Image from a shared/cached texture. */
    public Image(float x, float y, float width, float height, Texture texture) {
        super(x, y, width, height);
        this.texture = texture;
    }

    public int getNativeWidth() { return texture.getWidth(); }
    public int getNativeHeight() { return texture.getHeight(); }

    @Override
    protected void renderWidget() {
        texture.bind(); // lazy GL upload on first use
        // aspect-fit: scale to the largest size that fits the rect, centered
        float tw = texture.getWidth(), th = texture.getHeight();
        float s = Math.min(width / tw, height / th);
        float dw = tw * s, dh = th * s;
        GLUIRenderer.drawTextured(x + (width - dw) / 2f, y + (height - dh) / 2f, dw, dh);
    }
}
