package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.character.CustomModel;
import net.openvoxel.engine.character.PlayerRenderer;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.ui.GLUIRenderer;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Live 3D player doll for menus (inventory screens, character panels):
 * renders the real PlayerRenderer -- skin, custom model and its animations
 * -- inside the widget rect, MC-inventory style. The 2D UI pass is
 * interrupted briefly: viewport + scissor + depth are scoped to the rect,
 * the model is drawn with its own projection, then everything restores.
 *
 * Renderers are shared per (model|skin) pair so screens rebuilt on resize
 * (and the designer's per-frame rebuild) don't leak GL objects.
 */
public class PlayerPreview extends Widget {

    /** (modelPath|skinPath) -> shared renderer, created lazily on the render thread. */
    private static final Map<String, PlayerRenderer> SHARED = new HashMap<>();

    /** SHARED pins renderers (and their GL textures) for the whole session,
     *  so bound it: when the cap is hit, drop everything -- renderers are
     *  cheap to recreate on the next frame. APPEARANCE_IDS clears with it
     *  so stale objects re-register fresh ids instead of accumulating. */
    private static final int SHARED_MAX = 32;

    /** Collision-free identity ids for useAppearance keys. identityHashCode
     *  can collide and is recycled by the GC, which would alias two live
     *  appearances onto one renderer; a counter never reuses ids. */
    private static long nextAppearanceId = 1;
    private static final IdentityHashMap<Object, Long> APPEARANCE_IDS = new IdentityHashMap<>();

    private static long appearanceId(Object o) {
        if (o == null) return 0;
        Long id = APPEARANCE_IDS.get(o);
        if (id == null) {
            id = nextAppearanceId++;
            APPEARANCE_IDS.put(o, id);
        }
        return id;
    }

    private static void boundShared() {
        if (SHARED.size() > SHARED_MAX) {
            SHARED.clear();
            APPEARANCE_IDS.clear();
        }
    }

    private String modelPath = "";
    private String skinPath = "";
    private String pose = "idle"; // idle | walk | run
    private boolean spin = false;
    private float yawDeg = 180f; // model faces the viewer by default
    private float fov = 38f;
    private float zoom = 1f; // camera distance multiplier (bigger = further)

    private float walkPhase;
    private float spinYaw;
    private long lastNs;
    private String resolvedKey; // renderer cache key currently in use
    private String appearanceKey; // useAppearance override -- wins over props
    private CustomModel.Loaded appearanceModel; // refs for renderer (re)creation
    private Texture appearanceSkin;
    private String loadError;

    public PlayerPreview(float x, float y, float width, float height) {
        super(x, y, width, height);
    }

    /** Path to a .bbmodel custom model (file or classpath); "" = default player model. */
    public PlayerPreview model(String path) { modelPath = path == null ? "" : path; return this; }
    /** Skin texture path; "" = model's own texture / default debug skin. */
    public PlayerPreview skin(String path) { skinPath = path == null ? "" : path; return this; }
    /** idle | walk | run -- drives both procedural limbs and bbmodel state animations. */
    public PlayerPreview pose(String p) { pose = p == null ? "idle" : p; return this; }
    /** Turntable rotation on top of the base yaw. */
    public PlayerPreview spin(boolean s) { spin = s; return this; }
    /** Base facing in degrees (180 = looking at the viewer). */
    public PlayerPreview yaw(float deg) { yawDeg = deg; return this; }
    /** Camera distance multiplier: >1 frames wider (headroom), <1 closer. */
    public PlayerPreview zoom(float z) { if (z > 0.05f) zoom = z; return this; }

    /** In-game: show a specific appearance instead of the prop-configured one. */
    public void useAppearance(CustomModel.Loaded model, Texture skin) {
        appearanceModel = model;
        appearanceSkin = skin;
        // Renderer creation is deferred to resolveRenderer so an eviction
        // from the bounded SHARED cache recreates it transparently.
        appearanceKey = "custom:" + appearanceId(model) + ":" + appearanceId(skin);
    }

    @Override
    protected void renderWidget() {
        long now = System.nanoTime();
        float dt = lastNs == 0 ? 0f : (now - lastNs) / 1_000_000_000f;
        lastNs = now;
        boolean run = "run".equalsIgnoreCase(pose);
        boolean walk = run || "walk".equalsIgnoreCase(pose);
        if (walk) walkPhase += dt * (run ? 11f : 7f);
        if (spin) spinYaw += dt * 45f;

        PlayerRenderer pr = resolveRenderer();
        if (pr == null) {
            GLUIRenderer.drawPanel(x, y, width, height, 0.4f, 0.12f, 0.12f, 0.85f);
            GLUIRenderer.drawBorder(x, y, width, height, 1f, 0.8f, 0.3f, 0.3f, 1f);
            GLUIRenderer.drawText(loadError != null ? loadError : "model load failed",
                    x + 6, y + height / 2f, 0.55f, 1f, 1f, 1f, 1f);
            return;
        }

        // Scope the 3D render to the widget rect: save viewport, scissor the
        // rect, depth-clear just it, draw, restore. GL coordinates flip Y.
        // NOTE: use the int[] glGetIntegerv variant -- the IntBuffer variant
        // returns garbage on this JDK/LWJGL combo (verified experimentally).
        net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
        // The UI batch must not absorb the 3D sub-render's state changes:
        // flush everything accumulated so far first.
        GLUIRenderer.flush();
        int[] savedVp = new int[4];
        gfx.getViewport(savedVp);
        int[] savedScissor = new int[4];
        gfx.getScissorBox(savedScissor);
        boolean scissorWas = gfx.isScissorEnabled();
        boolean depthWas = gfx.isDepthTestEnabled();
        int winH = savedVp[3];
        // Widget coords are in the current UI space, which may be DESIGN
        // units inside a ScaleBox: map through the UI transform (scale +
        // translate) into true window pixels. GL coords flip Y.
        Matrix4f mv = GLUIRenderer.getModelView();
        // JOML is m<column><row>: translation lives in m30/m31 (NOT m03/m13).
        float wx0 = x * mv.m00() + mv.m30(), wy0 = y * mv.m11() + mv.m31();
        float wx1 = (x + width) * mv.m00() + mv.m30(), wy1 = (y + height) * mv.m11() + mv.m31();
        // Viewport/scissor take PHYSICAL framebuffer pixels; the mapped rect
        // is window (UI) coordinates. Scale on DPI-scaled displays. winH is
        // the saved viewport height, which is already physical.
        float sx = GLUIRenderer.getFbScaleX(), sy = GLUIRenderer.getFbScaleY();
        int vx = Math.round(Math.min(wx0, wx1) * sx), vw = Math.round(Math.abs(wx1 - wx0) * sx);
        int vh = Math.round(Math.abs(wy1 - wy0) * sy);
        int vy = Math.round(winH - Math.max(wy0, wy1) * sy);
        if (vw < 2 || vh < 2) return;

        gfx.viewport(vx, vy, vw, vh);
        gfx.setScissor(true, vx, vy, vw, vh);
        gfx.setDepthTest(true);
        gfx.clear(false, true);

        Matrix4f proj = new Matrix4f().perspective(
                (float) Math.toRadians(fov), (float) vw / Math.max(1, vh), 0.1f, 100f);
        // Fixed vertical fov: framing, not widget height, decides headroom.
        // Target ~chest height, camera pulled back enough for space above
        // the head of taller custom models.
        float dist = 3.5f * zoom;
        Matrix4f view = new Matrix4f().lookAt(0f, 1.6f, dist, 0f, 1.0f, 0f, 0f, 1f, 0f);

        int prPose = run ? PlayerRenderer.POSE_RUN : PlayerRenderer.POSE_NORMAL;
        pr.render(new Vector3f(0f, 0f, 0f), yawDeg + spinYaw, 0f, 0f,
                walkPhase, walk ? (run ? 1f : 0.8f) : 0f, prPose, 1f, proj, view);

        gfx.viewport(savedVp[0], savedVp[1], savedVp[2], savedVp[3]);
        if (scissorWas) {
            gfx.setScissor(true, savedScissor[0], savedScissor[1], savedScissor[2], savedScissor[3]);
        } else {
            gfx.setScissor(false, 0, 0, 0, 0);
        }
        if (!depthWas) gfx.setDepthTest(false); // the 2D pass expects it off
    }

    /** Resolves (once per prop change) the shared renderer for the configured props. */
    private PlayerRenderer resolveRenderer() {
        boundShared();
        if (appearanceKey != null) {
            return SHARED.computeIfAbsent(appearanceKey, k -> {
                PlayerRenderer r = new PlayerRenderer();
                r.setBrightnessOverride(1f); // UI doll: lit flat, not world-sampled
                if (appearanceModel != null) r.setModel(appearanceModel.data, appearanceSkin, appearanceModel.animations);
                else if (appearanceSkin != null) r.setSkin(appearanceSkin);
                return r;
            });
        }
        String key = modelPath + "|" + skinPath;
        if (key.equals(resolvedKey)) {
            PlayerRenderer cached = SHARED.get(resolvedKey);
            if (cached != null) return cached;
            // null: boundShared() evicted it -- fall through and recreate
        }
        resolvedKey = key;
        loadError = null;
        try {
            return SHARED.computeIfAbsent(key, k -> {
                PlayerRenderer r = new PlayerRenderer();
                r.setBrightnessOverride(1f); // UI doll: lit flat, not world-sampled
                if (!modelPath.isEmpty()) {
                    CustomModel.Loaded loaded;
                    try {
                        loaded = CustomModel.parse(readText(modelPath));
                    } catch (java.io.IOException ioe) {
                        throw new RuntimeException(ioe.getMessage(), ioe);
                    }
                    Texture tex = !skinPath.isEmpty() ? new Texture(skinPath)
                            : loaded.texturePath != null ? new Texture(loaded.texturePath) : null;
                    r.setModel(loaded.data, tex, loaded.animations);
                } else if (!skinPath.isEmpty()) {
                    r.setSkin(new Texture(skinPath));
                }
                return r;
            });
        } catch (Exception e) {
            loadError = e.getMessage() != null ? e.getMessage() : "load failed";
            resolvedKey = null; // retry next frame (file may appear)
            return null;
        }
    }

    private static String readText(String path) throws java.io.IOException {
        java.io.File f = new java.io.File(path);
        if (f.isFile()) return new String(java.nio.file.Files.readAllBytes(f.toPath()),
                java.nio.charset.StandardCharsets.UTF_8);
        try (java.io.InputStream in = PlayerPreview.class.getClassLoader().getResourceAsStream(path)) {
            if (in != null) return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        try (java.io.InputStream in = PlayerPreview.class.getClassLoader()
                .getResourceAsStream(path.startsWith("/") ? path.substring(1) : "/" + path)) {
            if (in != null) return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        throw new java.io.IOException("not found: " + path);
    }
}
