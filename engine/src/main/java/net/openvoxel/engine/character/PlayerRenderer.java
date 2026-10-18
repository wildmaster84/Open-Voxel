package net.openvoxel.engine.character;

import net.openvoxel.engine.rendering.ShaderProgram;
import net.openvoxel.engine.rendering.Texture;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;

/**
 * Renders a player model (debug Steve by default, custom .bbmodel after
 * import). Vertices are baked by ModelBuilder; per frame, each part gets a
 * model matrix T(feet) . Ry(bodyYaw) . T(pivot) . [Ry(headYaw)] . Rx(swing)
 * . T(-pivot). Parts animate by normalized name; unknown parts are static.
 * Fullbright, no backface culling (double-sided parts tolerate any winding).
 */
public final class PlayerRenderer {
    private int vao = 0, vbo = 0;
    private ShaderProgram shader;
    private int uProj, uView, uModel, uBrightness;

    private ModelData model;
    private ModelData defaultModel;
    /** Custom-model bone animations; null when the model has none. */
    private java.util.List<ModelAnimation> animations;
    /** Index into animations: the one currently playing; -1 = none. */
    private int activeAnim = -1;
    private float animTime; // seconds into the active animation
    private long lastFrameNs; // wall clock for animation advance
    private Texture skin;
    private Texture defaultSkin;
    private boolean ownsSkin; // custom texture to dispose on switch

    private FloatBuffer matBuf; // native — (re)allocated in ensureInit, freed in dispose
    private final Matrix4f tmp = new Matrix4f();

    private void ensureInit() {
        if (shader == null) {
            String v = "#version 330 core\n" +
                    "layout(location=0) in vec3 aPos;\n" +
                    "layout(location=1) in vec2 aUV;\n" +
                    "layout(location=2) in float aShade;\n" +
                    "uniform mat4 projection, view, model;\n" +
                    "out vec2 vUV;\n" +
                    "out float vShade;\n" +
                    "void main(){ vUV = aUV; vShade = aShade; gl_Position = projection * view * model * vec4(aPos,1.0); }";
            String f = "#version 330 core\n" +
                    "in vec2 vUV;\n" +
                    "in float vShade;\n" +
                    "uniform sampler2D uTex;\n" +
                    "out vec4 FragColor;\n" +
                    "uniform float uBrightness;\n" +
                    "void main(){ vec4 c = texture(uTex, vUV); if (c.a < 0.5) discard; FragColor = vec4(c.rgb * vShade * uBrightness, c.a); }";
            shader = new ShaderProgram(v, f);
            int prog = shader.getProgramId();
            uProj  = GL30.glGetUniformLocation(prog, "projection");
            uView  = GL30.glGetUniformLocation(prog, "view");
            uModel = GL30.glGetUniformLocation(prog, "model");
            uBrightness = GL30.glGetUniformLocation(prog, "uBrightness");
        }
        if (defaultSkin == null) defaultSkin = new Texture("textures/player/debug_skin.png");
        if (defaultModel == null) defaultModel = PlayerModel.createDefault();
        if (model == null) { model = defaultModel; skin = defaultSkin; }
        // setModel(data, null) before the first render defers with skin unset.
        if (skin == null) skin = defaultSkin;
        if (matBuf == null) matBuf = MemoryUtil.memAllocFloat(16);
        if (vao == 0) uploadVBO();
    }

    private void uploadVBO() {
        if (vbo != 0) GL30.glDeleteBuffers(vbo);
        if (vao != 0) GL30.glDeleteVertexArrays(vao);
        vao = GL30.glGenVertexArrays();
        vbo = GL30.glGenBuffers();
        float[] verts = model.vertices;
        FloatBuffer fb = MemoryUtil.memAllocFloat(verts.length);
        fb.put(verts).flip();
        GL30.glBindVertexArray(vao);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, vbo);
        GL30.glBufferData(GL30.GL_ARRAY_BUFFER, fb, GL30.GL_STATIC_DRAW);
        MemoryUtil.memFree(fb);
        GL30.glEnableVertexAttribArray(0);
        GL30.glVertexAttribPointer(0, 3, GL30.GL_FLOAT, false, ModelData.STRIDE * Float.BYTES, 0L);
        GL30.glEnableVertexAttribArray(1);
        GL30.glVertexAttribPointer(1, 2, GL30.GL_FLOAT, false, ModelData.STRIDE * Float.BYTES, 3L * Float.BYTES);
        GL30.glEnableVertexAttribArray(2);
        GL30.glVertexAttribPointer(2, 1, GL30.GL_FLOAT, false, ModelData.STRIDE * Float.BYTES, 5L * Float.BYTES);
        GL30.glBindVertexArray(0);
    }

    /** Swaps in a custom model. tex may be null to keep the default skin.
     *  Safe before the first render (GL resources build lazily). */
    public void setModel(ModelData data, Texture tex) {
        setModel(data, tex, null);
    }

    /** Swaps in a custom model with bone animations (from the .bbmodel file). */
    public void setModel(ModelData data, Texture tex, java.util.List<ModelAnimation> anims) {
        this.animations = anims != null && !anims.isEmpty() ? anims : null;
        this.activeAnim = -1; // state binding in render() owns selection
        this.animTime = 0f;
        this.baseAnim = null;
        this.baseAnimTime = 0f;
        if (ownsSkin && skin != null) skin.cleanup();
        ownsSkin = false;
        if (shader == null) {
            // Not initialized yet — defer GL work to first render.
            this.model = data;
            if (tex != null) { this.skin = tex; ownsSkin = true; }
            return;
        }
        this.model = data;
        this.skin = tex != null ? tex : defaultSkin;
        this.ownsSkin = tex != null;
        uploadVBO();
    }

    /** Keeps the current model, swaps only the skin texture. */
    public void setSkin(Texture tex) {
        if (tex == null) return;
        if (ownsSkin && skin != null) skin.cleanup();
        skin = tex;
        ownsSkin = true;
    }


    /**
     * @param feet      world position of the player's feet
     * @param bodyYawDeg  body facing (degrees, same convention as camera yaw)
     * @param headYawDeg  head yaw relative to the body (degrees)
     * @param headPitchDeg head pitch (degrees, camera convention)
     * @param walkPhase advance with distance walked (radians)
     * @param walkAmount 0..1, fades the swing when standing still
 * @param pose POSE_NORMAL/RUN/AIRBORNE/CROUCH/SIT — overall body posture
     */
 public static final int POSE_NORMAL = 0, POSE_RUN = 1, POSE_AIRBORNE = 2, POSE_CROUCH = 3,
         POSE_SIT = 4, POSE_RIDE = 5;

    /** Interact (attack/use) arm swing: wall-clock one-shot. */
    private static final float SWING_SECONDS = 0.28f;
    private volatile long swingStartNs = 0;
    /** Swing window in ns: the keyed swing animation's length when the model
     *  has one (capped at 2s), else the procedural 0.28s fallback. */
    private volatile long swingDurationNs = (long) (SWING_SECONDS * 1e9f);

    /** Starts the interact arm swing (left/right click). Thread-safe. */
    public void triggerSwing() {
        swingStartNs = System.nanoTime();
        int idx = findAnimation("swing", "attack", "interact", "use");
        float secs = idx >= 0 && animations != null
                ? Math.min(animations.get(idx).length, 2f) : SWING_SECONDS;
        swingDurationNs = (long) (secs * 1e9f);
    }

    /** 0..1 swing progress, or -1 when idle. */
    private float swingT() {
        long start = swingStartNs;
        if (start == 0) return -1f;
        float t = (System.nanoTime() - start) / (float) swingDurationNs;
        return t >= 1f ? -1f : t;
    }

    /** Finds an animation by name (normalized compare). First match wins. */
    private int findAnimation(String... names) {
        if (animations == null) return -1;
        for (String n : names) {
            String want = ModelData.normalizeName(n);
            for (int i = 0; i < animations.size(); i++)
                if (ModelData.normalizeName(animations.get(i).name).equals(want)) return i;
        }
        return -1;
    }

    /** Names the state machine binds to; a fallback must never match these. */
    private static final java.util.Set<String> STATE_NAMES = java.util.Set.of(
            "idle", "stand", "standing", "walk", "walking",
            "run", "sprint", "running", "sprinting",
            "airborne", "jump", "fly", "fall",
            "sneak", "sneaking", "crouch", "crouching",
            "sneak_walk", "crouch_walk", "sneakwalk",
            "swing", "attack", "interact", "use");

    /** First non-state-named animation (e.g. BlockBench's default
     *  "animation") — the pre-binding behavior played it continuously;
     *  it now serves as the concurrent base layer when no "animation" key
     *  exists. State-named animations are never used as a base. */
    private int legacyFallback() {
        if (animations == null || animations.isEmpty()) return -1;
        for (int i = 0; i < animations.size(); i++)
            if (!STATE_NAMES.contains(ModelData.normalizeName(animations.get(i).name)))
                return i;
        return -1;
    }

    /** The base layer index ("animation" key, else first non-state-named
     *  anim) — exposed for tests. */
    public int baseAnimationIndex() {
        int idx = findAnimation("animation");
        return idx >= 0 ? idx : legacyFallback();
    }

    /** Keyed swing animation for the in-progress swing, -1 = none. */
    private int keyedSwingIdx = -1;
    /** Hysteresis latch so low-speed frames don't flicker idle/walk. */
    private boolean moving;
    /** Base layer: the reserved "animation" key (or first non-state-named
     *  anim) plays CONTINUOUSLY, concurrent with any state animation. */
    private ModelAnimation baseAnim;
    private float baseAnimTime;
    /** NaN = sample world light at the render position (in-world use).
     *  UI dolls (menu previews) set a fixed value -- no world, no position. */
    private float brightnessOverride = Float.NaN;

    /** Fixes the model's brightness (1 = fully lit); NaN restores world
     *  light sampling. Used by menu/inventory previews. */
    public void setBrightnessOverride(float b) { brightnessOverride = b; }
    /** Scratch arrays for combining the state layer onto the base layer. */
    private final float[] sRot = new float[3], sPos = new float[3], sScale = new float[3];

    public void render(Vector3f feet, float bodyYawDeg, float headYawDeg, float headPitchDeg,
                       float walkPhase, float walkAmount, int pose,
                       Matrix4f projection, Matrix4f view) {
        render(feet, feet.x, feet.y, feet.z, bodyYawDeg, headYawDeg, headPitchDeg,
                walkPhase, walkAmount, pose, projection, view);
    }

    /** @param feet camera-relative position (model matrix)
     *  @param worldX world position — light sampling only (camera-relative
     *  rendering split the two; passing relative coords shades the model black). */
    public void render(Vector3f feet, double worldX, double worldY, double worldZ,
                       float bodyYawDeg, float headYawDeg, float headPitchDeg,
                       float walkPhase, float walkAmount, int pose,
                       Matrix4f projection, Matrix4f view) {
        ensureInit();
        advanceAnimationClock();

        boolean wasCull = GL30.glIsEnabled(GL30.GL_CULL_FACE);
        if (wasCull) GL30.glDisable(GL30.GL_CULL_FACE);

        shader.use();
        projection.get(0, matBuf); GL30.glUniformMatrix4fv(uProj, false, matBuf);
        view.get(0, matBuf);       GL30.glUniformMatrix4fv(uView, false, matBuf);
        skin.bind();
        GL30.glBindVertexArray(vao);

        // World lighting at the player's position (same formula as falling
        // blocks / the chunk shader): max(sky*day, block), floored at 0.12.
        float brightness = brightnessOverride;
        if (Float.isNaN(brightness)) {
            brightness = 1f;
            net.openvoxel.engine.VoxelEngine eng = net.openvoxel.engine.VoxelEngine.getEngine();
            net.openvoxel.engine.world.World w = eng != null ? eng.getWorld() : null;
            net.openvoxel.engine.light.LightEngine le = net.openvoxel.engine.VoxelEngine.getLightEngine();
            if (w != null && le != null) {
                float day = eng.getRenderer() != null ? eng.getRenderer().getDayFactor() : 1f;
                int bx = (int) Math.floor(worldX);
                int by = (int) Math.floor(worldY + 1.2); // sample at torso height
                int bz = (int) Math.floor(worldZ);
                float sky = le.sampleSkyLight01(w, bx, by, bz, day);
                float block = le.sampleBlockLight01(w, bx, by, bz);
                brightness = Math.max(Math.max(sky, block), 0.12f);
            }
        }
        GL30.glUniform1f(uBrightness, brightness);

        float swingT = swingT();
        // Keyframed state binding: a BlockBench animation named for the
        // current state (idle/walk/run/airborne/sneak/swing) DRIVES the limbs
        // and the procedural pose for that state is suppressed. Models
        // without matching animations keep the procedural behavior.
        keyedSwingIdx = swingT >= 0f ? findAnimation("swing", "attack", "interact", "use") : -1;
        if (walkAmount > 0.10f) moving = true;
        else if (walkAmount < 0.03f) moving = false;
        int desired;
         if (keyedSwingIdx >= 0) {
            desired = keyedSwingIdx;
         } else if (pose == POSE_RIDE) {
             // Passenger of a vehicle: straddle + hold pose.
             desired = findAnimation("riding", "ride");
         } else if (pose == POSE_SIT) {
             // Seated with no vehicle (ground, chair).
             desired = findAnimation("sit", "sitting");
        } else if (pose == POSE_RUN) {
            desired = findAnimation("run", "sprint", "running", "sprinting");
        } else if (pose == POSE_AIRBORNE) {
            desired = findAnimation("airborne", "jump", "fly", "fall");
        } else if (pose == POSE_CROUCH) {
            desired = moving ? findAnimation("sneak_walk", "crouch_walk", "sneakwalk") : -1;
            if (desired < 0) desired = findAnimation("sneak", "sneaking", "crouch", "crouching");
        } else {
            desired = moving ? findAnimation("walk", "walking")
                             : findAnimation("idle", "stand", "standing");
        }
        // "animation" is a reserved BASE LAYER: it plays continuously and
        // CONCURRENTLY with state animations — both sample and combine.
        // The state animation must not also be the base (skip when equal).
        int baseIdx = baseAnimationIndex();
        baseAnim = baseIdx >= 0 && baseIdx != desired && animations != null
                ? animations.get(baseIdx) : null;
        if (desired != activeAnim) {
            activeAnim = desired;
            animTime = 0f;
            lastFrameNs = 0; // next clock advance contributes no stale dt
        }
        boolean keyed = activeAnim >= 0;

        // Run swings wider; sneak keeps the normal cycle (MC behavior).
        // Suppressed while a keyframed animation drives the limbs.
         float amp = pose == POSE_RUN ? 1.15f : 0.8f;
         boolean seated = pose == POSE_SIT || pose == POSE_RIDE;
         float swing = keyed || seated ? 0f
                 : (float) Math.sin(walkPhase) * amp * walkAmount;
        // Crouch (MC sneak): torso leans forward about the waist; head and
        // arms inherit the lean HIERARCHICALLY (their pivots ride the torso's
        // rotation so the neck/shoulders stay attached); legs shift back to
        // keep the leaning body over the feet. Independent per-pivot rotation
        // dislocated the head/arms — that's what looked wrong.
        boolean crouch = pose == POSE_CROUCH;
        // Negative rotateX pitches a part's TOP forward (positive swings the
        // bottom forward — that's why the same sign reads as "forward" on
        // hanging arms but "backward" on the upright torso).
        float torsoLean = crouch && !keyed ? -0.5f : 0f; // rad, forward pitch (MC sneak)
        float torsoPX = 0f, torsoPY = 0.75f, torsoPZ = 0f;
        for (ModelData.Part pp : model.parts)
            if (pp.name.equals("torso") || pp.name.equals("body")) {
                torsoPX = pp.px; torsoPY = pp.py; torsoPZ = pp.pz; break;
            }
        Matrix4f upperLean = new Matrix4f()
                .translate(torsoPX, torsoPY, torsoPZ)
                .rotateX(torsoLean)
                .translate(-torsoPX, -torsoPY, -torsoPZ);
        float[] animRot = new float[3], animPos = new float[3], animScale = {1f, 1f, 1f};
        ModelAnimation anim = activeAnim >= 0 && animations != null
                ? animations.get(activeAnim) : null;
        // The keyed swing is a one-shot even if the .bbmodel marks it looping.
        float animT = anim == null ? 0f
                : keyedSwingIdx >= 0 ? Math.min(animTime, anim.length)
                : anim.wrapTime(animTime);
        for (ModelData.Part part : model.parts) {
            if (part.vertexCount == 0) continue;
            float angle = 0f, localYaw = 0f, offZ = 0f;
            boolean upperBody = false; // inherits the torso lean transform
            switch (part.name) {
                case "head":
                    // Counter the inherited torso lean so the view stays true.
                    angle = (float) Math.toRadians(-headPitchDeg) - torsoLean;
                    localYaw = (float) Math.toRadians(headYawDeg);
                    upperBody = true;
                    break;
                case "torso":
                case "body":
                    upperBody = true; // lean comes from the upperLean matrix
                    break;
                 case "arm_l":
                     angle = swing;
                     upperBody = true;
                     // Riding: hands held forward (holding on).
                     if (pose == POSE_RIDE && !keyed) angle = 0.5f;
                     else if (pose == POSE_AIRBORNE && !keyed) angle = 0.55f;
                     break;
                 case "arm_r":
                     angle = -swing;
                     upperBody = true;
                     if (pose == POSE_RIDE && !keyed) angle = 0.5f;
                     else if (pose == POSE_AIRBORNE && !keyed) angle = 0.55f;
                    // Interact swing: forward chop on the player's right arm.
                    // Positive rotateX pitches a hanging arm forward. Only the
                    // fallback — a keyframed swing animation replaces this.
                    if (swingT >= 0f && keyedSwingIdx < 0)
                        angle = 1.9f * (float) Math.sin(Math.PI * swingT);
                    break;
                  case "leg_l":
                      angle = -swing;
                      // Seated: both legs swing forward at the hip. Riding is
                      // a slightly lower straddle; sitting kicks fully up.
                      // Positive rotateX pitches a hanging leg forward.
                      if (pose == POSE_SIT && !keyed) angle = 1.5f;
                      else if (pose == POSE_RIDE && !keyed) angle = 1.35f;
                      else if (pose == POSE_AIRBORNE && !keyed) angle = 0.30f;
                      else if (crouch && !keyed) offZ = 0.25f; // legs shift back under the lean
                      break;
                  case "leg_r":
                      angle = swing;
                      if (pose == POSE_SIT && !keyed) angle = 1.5f;
                      else if (pose == POSE_RIDE && !keyed) angle = 1.35f;
                      else if (pose == POSE_AIRBORNE && !keyed) angle = -0.20f;
                      else if (crouch && !keyed) offZ = 0.25f;
                      break;
                default: break; // static
            }
            // Custom-model bone animation (rotation/position/scale about the
            // pivot). Sampled per part; no track -> identity (anim=false).
            boolean hasAnim = false;
            animRot[0] = animRot[1] = animRot[2] = 0f;
            animPos[0] = animPos[1] = animPos[2] = 0f;
            animScale[0] = animScale[1] = animScale[2] = 1f;
            if (anim != null) {
                hasAnim = anim.sample(part.uuid, part.name, animT, animRot, animPos, animScale);
            }
            // Base layer ("animation" key) plays concurrently: additive on
            // top of whatever the state layer produced.
            if (baseAnim != null) {
                sRot[0] = sRot[1] = sRot[2] = 0f;
                sPos[0] = sPos[1] = sPos[2] = 0f;
                sScale[0] = sScale[1] = sScale[2] = 1f;
                if (baseAnim.sample(part.uuid, part.name, baseAnim.wrapTime(baseAnimTime),
                        sRot, sPos, sScale)) {
                    animRot[0] += sRot[0]; animRot[1] += sRot[1]; animRot[2] += sRot[2];
                    animPos[0] += sPos[0]; animPos[1] += sPos[1]; animPos[2] += sPos[2];
                    animScale[0] *= sScale[0]; animScale[1] *= sScale[1]; animScale[2] *= sScale[2];
                    hasAnim = true;
                }
            }
            tmp.identity()
                    .translate(feet.x, feet.y, feet.z)
                    .rotateY((float) Math.toRadians(bodyYawDeg));
            // Head/arms ride the torso's lean so their pivots stay attached.
            if (upperBody) tmp.mul(upperLean);
            tmp.translate(part.px + (hasAnim ? animPos[0] / 16f : 0f),
                          part.py + (hasAnim ? animPos[1] / 16f : 0f),
                          part.pz + offZ + (hasAnim ? animPos[2] / 16f : 0f))
                    .rotateY(localYaw)
                    .rotateX(angle)
                    .rotateY((float) Math.toRadians(hasAnim ? animRot[1] : 0f))
                    .rotateX((float) Math.toRadians(hasAnim ? animRot[0] : 0f))
                    .rotateZ((float) Math.toRadians(hasAnim ? animRot[2] : 0f))
                    .scale(hasAnim ? animScale[0] : 1f,
                           hasAnim ? animScale[1] : 1f,
                           hasAnim ? animScale[2] : 1f)
                    .translate(-part.px, -part.py, -(part.pz + offZ));
            tmp.get(0, matBuf);
            GL30.glUniformMatrix4fv(uModel, false, matBuf);
            GL30.glDrawArrays(GL30.GL_TRIANGLES, part.startVertex, part.vertexCount);
        }

        GL30.glBindVertexArray(0);
        GL30.glUseProgram(0);
        if (wasCull) GL30.glEnable(GL30.GL_CULL_FACE);
    }

    /** Advances the animation clock with the wall clock (called per frame). */
    private void advanceAnimationClock() {
        long now = System.nanoTime();
        if (lastFrameNs != 0) {
            float dt = (now - lastFrameNs) / 1_000_000_000f;
            if (activeAnim >= 0) animTime += dt;
            if (baseAnim != null) baseAnimTime += dt;
        }
        lastFrameNs = now;
    }

    public void dispose() {
        if (vbo != 0) GL30.glDeleteBuffers(vbo);
        if (vao != 0) GL30.glDeleteVertexArrays(vao);
        if (shader != null) shader.delete();
        if (defaultSkin != null) defaultSkin.cleanup();
        if (ownsSkin && skin != null) skin.cleanup();
        if (matBuf != null) { MemoryUtil.memFree(matBuf); matBuf = null; } // native buffer — reallocated by ensureInit
        vbo = vao = 0; shader = null;
        model = null; defaultModel = null;
        defaultSkin = null; skin = null; ownsSkin = false;
    }
}
