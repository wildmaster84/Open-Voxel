package net.openvoxel.client;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.rendering.Texture;

/**
 * Per-connection cache of server-pushed UI image assets (protocol v9,
 * UI_ASSET). The server sends bounded PNGs (64KB, 256x256 max) before
 * opening a UI; this class decodes them into lazily-uploaded engine
 * Textures (GL upload happens on first bind, i.e. the render thread) and
 * frees them when the connection ends.
 *
 * <p>Safety: the caps are enforced here on receipt, and decode failures
 * (garbage bytes from a hostile server) just drop the asset -- image
 * elements referencing it render a placeholder.
 */
public final class UiTextures {

    private static final Map<String, Texture> TEXTURES = new ConcurrentHashMap<>();

    private UiTextures() {}

    /** Net thread: decode and cache one pushed asset. Over-capped or
     *  corrupt assets are dropped. */
    public static void put(String assetId, byte[] png) {
        if (assetId == null || assetId.isEmpty()
                || assetId.length() > Protocol.UI_MAX_ID) return;
        if (png == null || png.length == 0
                || png.length > Protocol.UI_MAX_ASSET_BYTES) return;
        if (TEXTURES.size() >= Protocol.UI_MAX_ASSETS && !TEXTURES.containsKey(assetId)) return;
        try {
            Texture t = new Texture(png);
            if (t.getWidth() <= 0 || t.getWidth() > Protocol.UI_MAX_ASSET_DIM
                    || t.getHeight() <= 0 || t.getHeight() > Protocol.UI_MAX_ASSET_DIM) {
                return; // over-size or corrupt: drop
            }
            TEXTURES.put(assetId, t);
        } catch (RuntimeException e) {
            System.out.println("[ui] dropping bad asset '" + assetId + "': " + e.getMessage());
        }
    }

    /** Render thread: the texture for an asset, or null if unknown/bad. */
    public static Texture get(String assetId) {
        return TEXTURES.get(assetId);
    }

    /** Render thread (via runOnMainThread): drop everything on disconnect. */
    public static void clearAll() {
        for (Texture t : TEXTURES.values()) {
            try { t.cleanup(); } catch (RuntimeException ignored) {}
        }
        TEXTURES.clear();
    }
}
