package net.openvoxel.engine.character;

import net.openvoxel.engine.rendering.ShaderProgram;
import net.openvoxel.engine.rendering.Texture;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;
import net.openvoxel.engine.world.block.Block;

public final class PlayerRenderer {
    private net.openvoxel.engine.gfx.GfxMesh mesh;
    private ShaderProgram shader;

    private ModelData model;
    private ModelData defaultModel;
    private java.util.List<ModelAnimation> animations;
    private int activeAnim = -1;
    private float animTime;
    private long lastFrameNs;
    private Texture skin;
    private Texture defaultSkin;
    private boolean ownsSkin;

    private FloatBuffer matBuf;
    private final Matrix4f tmp = new Matrix4f();

    private void ensureInit() {
        if (shader == null) {
            shader = new ShaderProgram(net.openvoxel.engine.rendering.ShaderSources.PLAYER_VERT,
                    net.openvoxel.engine.rendering.ShaderSources.PLAYER_FRAG);
        }
        if (defaultSkin == null) defaultSkin = new Texture("textures/player/debug_skin.png");
        if (defaultModel == null) defaultModel = PlayerModel.createDefault();
        if (model == null) { model = defaultModel; skin = defaultSkin; }
        if (skin == null) skin = defaultSkin;
        if (matBuf == null) matBuf = MemoryUtil.memAllocFloat(16);
        if (mesh == null) uploadVBO();
    }

    private void uploadVBO() {
        net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
        if (mesh != null) gfx.deleteMesh(mesh);
        float[] verts = model.vertices;
        mesh = gfx.createMesh(new int[]{3, 2, 1}, false);
        FloatBuffer fb = MemoryUtil.memAllocFloat(verts.length);
        fb.put(verts).flip();
        gfx.uploadMeshData(mesh, fb, verts.length);
        MemoryUtil.memFree(fb);
    }

    public void setModel(ModelData data, Texture tex) {
        setModel(data, tex, null);
    }

    public void setModel(ModelData data, Texture tex, java.util.List<ModelAnimation> anims) {
        this.animations = anims != null && !anims.isEmpty() ? anims : null;
        this.activeAnim = -1;
        this.animTime = 0f;
        this.baseAnim = null;
        this.baseAnimTime = 0f;
        if (ownsSkin && skin != null) skin.cleanup();
        ownsSkin = false;
        if (shader == null) {
            this.model = data;
            if (tex != null) { this.skin = tex; ownsSkin = true; }
            return;
        }
        this.model = data;
        this.skin = tex != null ? tex : defaultSkin;
        this.ownsSkin = tex != null;
        uploadVBO();
    }

    public void setSkin(Texture tex) {
        if (tex == null) return;
        if (ownsSkin && skin != null) skin.cleanup();
        skin = tex;
        ownsSkin = true;
    }

    public static final int POSE_NORMAL = 0, POSE_RUN = 1, POSE_AIRBORNE = 2, POSE_CROUCH = 3, POSE_SIT = 4, POSE_RIDE = 5;

    private static final float SWING_SECONDS = 0.28f;
    private volatile long swingStartNs = 0;
    private volatile long swingDurationNs = (long) (SWING_SECONDS * 1e9f);

    public void triggerSwing() {
        swingStartNs = System.nanoTime();
        int idx = findAnimation("swing", "attack", "interact", "use");
        float secs = idx >= 0 && animations != null
                ? Math.min(animations.get(idx).length, 2f) : SWING_SECONDS;
        swingDurationNs = (long) (secs * 1e9f);
    }

    private float swingT() {
        long start = swingStartNs;
        if (start == 0) return -1f;
        float t = (System.nanoTime() - start) / (float) swingDurationNs;
        return t >= 1f ? -1f : t;
    }

    private int findAnimation(String... names) {
        if (animations == null) return -1;
        for (String n : names) {
            String want = ModelData.normalizeName(n);
            for (int i = 0; i < animations.size(); i++)
                if (ModelData.normalizeName(animations.get(i).name).equals(want)) return i;
        }
        return -1;
    }

    private static final java.util.Set<String> STATE_NAMES = java.util.Set.of(
            "idle", "stand", "standing", "walk", "walking",
            "run", "sprint", "running", "sprinting",
            "airborne", "jump", "fly", "fall",
            "sneak", "sneaking", "crouch", "crouching",
            "sneak_walk", "crouch_walk", "sneakwalk",
            "swing", "attack", "interact", "use");

    private int legacyFallback() {
        if (animations == null || animations.isEmpty()) return -1;
        for (int i = 0; i < animations.size(); i++)
            if (!STATE_NAMES.contains(ModelData.normalizeName(animations.get(i).name)))
                return i;
        return -1;
    }

    public int baseAnimationIndex() {
        int idx = findAnimation("animation");
        return idx >= 0 ? idx : legacyFallback();
    }

    private int keyedSwingIdx = -1;
    private boolean moving;
    private ModelAnimation baseAnim;
    private float baseAnimTime;
    private float brightnessOverride = Float.NaN;

    public void setBrightnessOverride(float b) { brightnessOverride = b; }
    private final float[] sRot = new float[3], sPos = new float[3], sScale = new float[3];

    public void render(Vector3f feet, float bodyYawDeg, float headYawDeg, float headPitchDeg,
                       float walkPhase, float walkAmount, int pose, float scale,
                       Matrix4f projection, Matrix4f view) {
        render(feet, feet.x, feet.y, feet.z, bodyYawDeg, headYawDeg, headPitchDeg,
                walkPhase, walkAmount, pose, scale, projection, view);
    }

    public void render(Vector3f feet, double worldX, double worldY, double worldZ,
                       float bodyYawDeg, float headYawDeg, float headPitchDeg,
                       float walkPhase, float walkAmount, int pose, float scale,
                       Matrix4f projection, Matrix4f view) {
        ensureInit();
        advanceAnimationClock();

        net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
        boolean wasCull = gfx.isCullFaceEnabled();
        if (wasCull) gfx.setCullFace(false);

        shader.use();
        projection.get(0, matBuf); shader.uniformMatrix4("projection", matBuf);
        view.get(0, matBuf);       shader.uniformMatrix4("view", matBuf);
        skin.bind();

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
            shader.uniform1f("uBrightness", brightness);

        float swingT = swingT();
        keyedSwingIdx = swingT >= 0f ? findAnimation("swing", "attack", "interact", "use") : -1;
        if (walkAmount > 0.10f) moving = true;
        else if (walkAmount < 0.03f) moving = false;
        int desired;
         if (keyedSwingIdx >= 0) {
            desired = keyedSwingIdx;
         } else if (pose == POSE_RIDE) {
             desired = findAnimation("riding", "ride");
         } else if (pose == POSE_SIT) {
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
        int baseIdx = baseAnimationIndex();
        baseAnim = baseIdx >= 0 && baseIdx != desired && animations != null
                ? animations.get(baseIdx) : null;
        if (desired != activeAnim) {
            activeAnim = desired;
            animTime = 0f;
        }
        boolean keyed = activeAnim >= 0;

        float amp = pose == POSE_RUN ? 1.15f : 0.8f;
        boolean seated = pose == POSE_SIT || pose == POSE_RIDE;
        float swing = keyed || seated ? 0f
                 : (float) Math.sin(walkPhase) * amp * walkAmount;
        boolean crouch = pose == POSE_CROUCH;
        float torsoLean = crouch && !keyed ? -0.5f : 0f;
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
        float animT = anim == null ? 0f
                : keyedSwingIdx >= 0 ? Math.min(animTime, anim.length)
                : anim.wrapTime(animTime);
        for (ModelData.Part part : model.parts) {
            if (part.vertexCount == 0) continue;
            float angle = 0f, localYaw = 0f, offZ = 0f;
            boolean upperBody = false;
            switch (part.name) {
                case "head":
                    angle = (float) Math.toRadians(-headPitchDeg) - torsoLean;
                    localYaw = (float) Math.toRadians(headYawDeg);
                    upperBody = true;
                    break;
                case "torso":
                case "body":
                    upperBody = true;
                    break;
                 case "arm_l":
                     angle = swing;
                     upperBody = true;
                     if (pose == POSE_RIDE && !keyed) angle = 0.5f;
                     else if (pose == POSE_AIRBORNE && !keyed) angle = 0.55f;
                     break;
                 case "arm_r":
                     angle = -swing;
                     upperBody = true;
                     if (pose == POSE_RIDE && !keyed) angle = 0.5f;
                     else if (pose == POSE_AIRBORNE && !keyed) angle = 0.55f;
                    if (swingT >= 0f && keyedSwingIdx < 0)
                        angle = 1.9f * (float) Math.sin(Math.PI * swingT);
                    break;
                  case "leg_l":
                      angle = -swing;
                      if (pose == POSE_SIT && !keyed) angle = 1.5f;
                      else if (pose == POSE_RIDE && !keyed) angle = 1.35f;
                      else if (pose == POSE_AIRBORNE && !keyed) angle = 0.30f;
                      else if (crouch && !keyed) offZ = 0.25f;
                      break;
                  case "leg_r":
                      angle = swing;
                      if (pose == POSE_SIT && !keyed) angle = 1.5f;
                      else if (pose == POSE_RIDE && !keyed) angle = 1.35f;
                      else if (pose == POSE_AIRBORNE && !keyed) angle = -0.20f;
                      else if (crouch && !keyed) offZ = 0.25f;
                      break;
                default: break;
            }
            boolean hasAnim = false;
            animRot[0] = animRot[1] = animRot[2] = 0f;
            animPos[0] = animPos[1] = animPos[2] = 0f;
            animScale[0] = animScale[1] = animScale[2] = 1f;
            if (anim != null) {
                hasAnim = anim.sample(part.uuid, part.name, animT, animRot, animPos, animScale);
            }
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
                    .scale(scale)
                    .rotateY((float) Math.toRadians(bodyYawDeg));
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
            shader.uniformMatrix4("model", matBuf);
            gfx.drawMeshRange(mesh, part.startVertex, part.vertexCount, false);
        }

        gfx.useProgram(null);
        if (wasCull) gfx.setCullFace(true);
    }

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
        if (mesh != null) { net.openvoxel.engine.gfx.Gfx.get().deleteMesh(mesh); mesh = null; }
        if (shader != null) shader.delete();
        if (defaultSkin != null) defaultSkin.cleanup();
        if (ownsSkin && skin != null) skin.cleanup();
        if (matBuf != null) { MemoryUtil.memFree(matBuf); matBuf = null; } // native buffer; reallocated by ensureInit
        shader = null;
        model = null; defaultModel = null;
        defaultSkin = null; skin = null; ownsSkin = false;
    }
}
