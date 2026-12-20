package net.openvoxel.client.net;

import net.openvoxel.engine.character.CustomModel;
import net.openvoxel.engine.character.ModelData;
import net.openvoxel.engine.character.PlayerModel;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.client.ClientMain;
import net.openvoxel.client.SessionInfo;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;


public final class AppearanceLoader {
    private static volatile CustomModel.Loaded localModel;
    private static volatile Texture localSkin;
    private static volatile long localVersion;

    public static CustomModel.Loaded getLocalModel() { return localModel; }
    public static Texture getLocalSkin() { return localSkin; }
    public static long getLocalVersion() { return localVersion; }

    public static void loadAsync() {
        SessionInfo s = ClientMain.getSession();
        if (s == null || !s.isLoggedIn()) return;
        loadForAsync(s.authServer, s.uuid);
    }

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

    private static void apply(String base, byte[] skin, String modelJson, String uuid) {
        CustomModel.Loaded loaded = null;
        if (modelJson != null) loaded = CustomModel.parse(modelJson);

        final CustomModel.Loaded fLoaded = loaded;
        final byte[] fSkin = skin;
        final String texturePath = loaded != null ? loaded.texturePath : null;
        ClientMain.runOnMainThread(() -> {
            try {
                var localRenderer = ClientMain.getEngine().getRenderer();
                RemotePlayers.Player remote = ClientMain.getNet() != null
                        ? ClientMain.getNet().getRemotePlayers().get(uuid) : null;
                SessionInfo sess = ClientMain.getSession();
                boolean isLocal = sess != null && uuid.equals(sess.uuid);
                if (isLocal) remote = null;
                Texture skinTex = null;
                if (fSkin != null) {
                    try { skinTex = new Texture(fSkin); }
                    catch (Exception e) { System.out.println("[appearance] bad skin, using default"); }
                }
                if (remote != null) {
                    Texture tex = pickTexture(skinTex, texturePath);
                    ModelData data = fLoaded != null ? fLoaded.data
                            : PlayerModel.createDefault();
                    remote.renderer.setModel(data, tex,
                            fLoaded != null ? fLoaded.animations : null);
                    remote.noteModel(data);
                    remote.entity.hitboxFromModel(data);
                    remote.appearanceLoaded = true;
                } else if (fLoaded != null) {
                    Texture tex = pickTexture(skinTex, texturePath);
                    localRenderer.getPlayerRenderer().setModel(fLoaded.data, tex,
                            fLoaded.animations);
                    if (ClientMain.getEngine().getLocalPlayer() != null)
                        ClientMain.getEngine().getLocalPlayer().hitboxFromModel(fLoaded.data);
                    localModel = fLoaded;
                    localSkin = tex;
                    localVersion++;
                    System.out.println("[appearance] custom model applied");
                } else if (fSkin != null) {
                    localRenderer.getPlayerRenderer().setSkin(skinTex);
                    if (ClientMain.getEngine().getLocalPlayer() != null)
                        ClientMain.getEngine().getLocalPlayer()
                                .hitboxFromModel(PlayerModel.createDefault());
                    localModel = null;
                    localSkin = skinTex;
                    localVersion++;
                    System.out.println("[appearance] skin applied");
                }
            } catch (Exception e) {
                System.out.println("[appearance] apply failed: " + e.getMessage());
            }
        });
    }

    private static Texture pickTexture(Texture skinTex, String texturePath) {
        if (skinTex != null) return skinTex;
        return texturePath != null ? new Texture(texturePath) : null;
    }

    private static byte[] httpGetBytes(String url, int cap) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(10000);
        int code = c.getResponseCode();
        if (code == 404) return null;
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
