package game.net;

import engine.character.CustomModel;
import engine.rendering.Texture;
import game.ClientMain;
import game.SessionInfo;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Pulls the local player's skin + custom model from the auth server and
 * applies them to the third-person renderer. Runs on a background thread;
 * GL work (Texture creation, VBO swap) is deferred to the main thread via
 * the engine's first-frame/world-tick hook — GL calls off-thread crash.
 *
 * Failure is always soft: any miss (offline, no skin uploaded, bad model)
 * leaves the default debug model in place.
 */
public final class AppearanceLoader {

    public static void loadAsync() {
        SessionInfo s = ClientMain.getSession();
        if (s == null || !s.isLoggedIn()) return;
        loadForAsync(s.authServer, s.uuid);
    }

    /** Loads another player's appearance (remote players). */
    public static void loadForAsync(String authServer, String uuid) {
        Thread t = new Thread(() -> {
            try {
                String base = trimSlash(authServer);
                byte[] skin = httpGetBytes(base + "/skins/" + uuid + ".png", 256 * 1024);
                String modelJson = httpGetString(base + "/models/" + uuid + ".json", 256 * 1024);
                apply(base, skin, modelJson, uuid);
            } catch (Exception e) {
                System.out.println("[appearance] load skipped: " + e.getMessage());
            }
        }, "appearance-loader");
        t.setDaemon(true);
        t.start();
    }

    /** Runs on the loader thread; schedules GL work on the main thread. */
    private static void apply(String base, byte[] skin, String modelJson, String uuid) {
        // Parse + validate the model off-thread (CPU work, no GL).
        CustomModel.Loaded loaded = null;
        if (modelJson != null) loaded = CustomModel.parse(modelJson);

        final CustomModel.Loaded fLoaded = loaded;
        final byte[] fSkin = skin;
        final String texturePath = loaded != null ? loaded.texturePath : null;
        ClientMain.runOnMainThread(() -> {
            try {
                // Own uuid -> local third-person model; other uuids ->
                // the remote player entry (may have left meanwhile).
                var localRenderer = ClientMain.getEngine().getRenderer();
                RemotePlayers.Player remote = ClientMain.getNet() != null
                        ? ClientMain.getNet().getRemotePlayers().get(uuid) : null;
                // Texture creation is GL work — must happen on this thread.
                Texture skinTex = null;
                if (fSkin != null) {
                    try { skinTex = new Texture(fSkin); }
                    catch (Exception e) { System.out.println("[appearance] bad skin, using default"); }
                }
                if (remote != null) {
                    // Uploaded skin wins: the model's embedded texture is
                    // whatever was open in BlockBench at export time, not the
                    // player's chosen skin.
                    Texture tex = skinTex != null ? skinTex
                            : (texturePath != null ? new Texture(texturePath) : null);
                    remote.renderer.setModel(fLoaded != null ? fLoaded.data
                            : engine.character.PlayerModel.createDefault(), tex,
                            fLoaded != null ? fLoaded.animations : null);
                    remote.appearanceLoaded = true;
                } else if (fLoaded != null) {
                    // Custom model: uploaded skin wins over the model's
                    // embedded texture (stale BlockBench export); fall back
                    // to embedded, else the model's own default.
                    Texture tex = skinTex != null ? skinTex
                            : (texturePath != null ? new Texture(texturePath) : null);
                    localRenderer.getPlayerRenderer().setModel(fLoaded.data, tex,
                            fLoaded.animations);
                    System.out.println("[appearance] custom model applied");
                } else if (fSkin != null) {
                    // Skin only: default model with the uploaded skin.
                    localRenderer.getPlayerRenderer().setSkin(skinTex);
                    System.out.println("[appearance] skin applied");
                }
            } catch (Exception e) {
                System.out.println("[appearance] apply failed: " + e.getMessage());
            }
        });
    }

    private static byte[] httpGetBytes(String url, int cap) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(10000);
        int code = c.getResponseCode();
        if (code == 404) return null; // nothing uploaded — fine
        if (code != 200) throw new IOException("HTTP " + code + " for " + url);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (out.size() + n > cap) throw new IOException("response too large");
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static String httpGetString(String url, int cap) throws IOException {
        byte[] b = httpGetBytes(url, cap);
        return b == null ? null : new String(b, StandardCharsets.UTF_8);
    }

    private static String trimSlash(String s) {
        return s != null && s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    private AppearanceLoader() {}
}
