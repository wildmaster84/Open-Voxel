package net.openvoxel.engine.particles;

import net.openvoxel.engine.gfx.Gfx;
import net.openvoxel.engine.gfx.GfxMesh;
import net.openvoxel.engine.nbt.NbtCompound;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.rendering.ShaderProgram;
import net.openvoxel.engine.rendering.ShaderSources;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.AbstractBlock;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Client-side square-particle system. Particles are camera-facing quads
 * (voxel feel), solid-colored, driven entirely by {@link ParticleDefinition}
 * JSON styles. One batched dynamic mesh per frame through the WorldQuads
 * shader — no per-particle draws.
 *
 * Usage:
 *   burst:   ParticleEngine.spawn("block_bits", x, y, z, tintColor);
 *   emitter: ParticleEngine.ambientFromNbt(stack.data(), x, y, z, dt);
 *            // reads the "particles" NBT tag every frame while the source
 *            // exists — attach particle styles to anything with NBT.
 *
 * Spawns are thread-safe (queued): block updates arrive on the net thread,
 * simulation and rendering run on the render thread.
 */
public final class ParticleEngine {
    private static final int MAX = 4096;

    // ---- SoA pool (ring: spawning overwrites the oldest) ----
    private static final double[] px = new double[MAX];
    private static final double[] py = new double[MAX];
    private static final double[] pz = new double[MAX];
    private static final float[] vx = new float[MAX];
    private static final float[] vy = new float[MAX];
    private static final float[] vz = new float[MAX];
    private static final float[] age = new float[MAX];     // <=0 = dead
    private static final float[] life = new float[MAX];
    private static final float[] size = new float[MAX];
    private static final boolean[] shrink = new boolean[MAX];
    private static final float[] grav = new float[MAX];
    private static final float[] drag = new float[MAX];
    private static final float[] bounce = new float[MAX];
    /** Kill on solid contact instead of passing through (weather drops). */
    private static final boolean[] dieG = new boolean[MAX];
    /** Quad height/width ratio along world up (rain streaks); 1 = square. */
    private static final float[] str = new float[MAX];
    private static final float[] cr = new float[MAX];
    private static final float[] cg = new float[MAX];
    private static final float[] cb = new float[MAX];
    private static final float[] cr2 = new float[MAX];
    private static final float[] cg2 = new float[MAX];
    private static final float[] cb2 = new float[MAX];
    private static final float[] alphaS = new float[MAX];
    private static final float[] alphaE = new float[MAX];
    /** Per-particle world-light multiplier, resampled each tick. */
    private static final float[] light = new float[MAX];
    private static int cursor;
    private static final Random rand = new Random();

    /** One queued spawn request (any thread -> render thread). */
    private static final class SpawnReq {
        final ParticleDefinition def;
        final double x, y, z;
        final int count, colorOverride;
        /** Direct mode: exact position/velocity/size, no def randomization. */
        final boolean direct;
        /** At-position mode: exact position, def-randomized motion. */
        boolean atPos;
        final float vx, vy, vz, sizeScale;
        SpawnReq(ParticleDefinition def, double x, double y, double z, int count, int colorOverride) {
            this(def, x, y, z, count, colorOverride, false, 0, 0, 0, 1);
        }
        SpawnReq(ParticleDefinition def, double x, double y, double z, int count, int colorOverride,
                 boolean direct, float vx, float vy, float vz, float sizeScale) {
            this.def = def; this.x = x; this.y = y; this.z = z;
            this.count = count; this.colorOverride = colorOverride;
            this.direct = direct; this.vx = vx; this.vy = vy; this.vz = vz;
            this.sizeScale = sizeScale;
        }
    }
    private static final ConcurrentLinkedQueue<SpawnReq> PENDING = new ConcurrentLinkedQueue<>();

    // ---- render state ----
    private static ShaderProgram shader;
    private static GfxMesh mesh;        // layout {pos3, uv2, color4}
    private static FloatBuffer verts;
    private static FloatBuffer matBuffer;
    private static long whiteTex;

    private ParticleEngine() {}

    // ------------------------------------------------------------------
    // Spawning
    // ------------------------------------------------------------------

    /** Burst of the def's configured count, no color override. */
    public static void spawn(String id, double x, double y, double z) {
        spawn(id, x, y, z, -1);
    }

    /**
     * Burst with an optional tint (used by "#texture" color defs, e.g. a
     * block's average texture color for break debris).
     *
     * @param colorOverride 0xRRGGBB tint, or -1 for the def's own color
     */
    public static void spawn(String id, double x, double y, double z, int colorOverride) {
        ParticleDefinition def = ParticleDefinition.get(id);
        if (def == null) return;
        int n = def.countMin + (def.countMax > def.countMin
                ? rand.nextInt(def.countMax - def.countMin + 1) : 0);
        PENDING.add(new SpawnReq(def, x, y, z, Math.max(1, n), colorOverride));
    }

    /**
     * Fully-controlled spawn for scripted/plugin effects: exact position,
     * exact velocity, size multiplier — the def's offset/velocity/size
     * randomization is bypassed (lifetime, colors, drag, gravity, bounce
     * still come from the style). This is what orbit rings, spirals, and
     * other choreographed effects use.
     *
     * @param color 0xRRGGBB tint or -1 for the def's own color
     * @param sizeScale 1 = def size; 0.5 = half; 2 = double
     */
    public static void spawnDirect(String id, double x, double y, double z, int count,
                                   int color, float vx, float vy, float vz, float sizeScale) {
        ParticleDefinition def = ParticleDefinition.get(id);
        if (def == null) return;
        PENDING.add(new SpawnReq(def, x, y, z, Math.max(1, count), color,
                true, vx, vy, vz, sizeScale));
    }

    /**
     * Def-randomized velocity/lifetime/size at an exact caller-chosen
     * position. Weather columns use this: the caller owns WHERE (a sky-lit
     * disc around the camera), the style owns HOW it moves and dies.
     *
     * @param color 0xRRGGBB tint or -1 for the def's own color
     */
    public static void spawnAt(String id, double x, double y, double z, int color) {
        ParticleDefinition def = ParticleDefinition.get(id);
        if (def == null) return;
        SpawnReq req = new SpawnReq(def, x, y, z, 1, color);
        req.atPos = true;
        PENDING.add(req);
    }

    /**
     * NBT-attached ambient particles: call every frame while the source
     * (entity, item stack, block entity) exists. Tag forms:
     *   "particles": "dust"                              — style, default rate
     *   "particles": {"id": "dust", "rate": 6,
     *                 "color": "#ffd764", "count": 2}
     * Anything carrying an NbtCompound can advertise particles this way.
     */
    public static void ambientFromNbt(NbtCompound data, double x, double y, double z, float dt) {
        if (data == null || !data.has("particles")) return;
        String id = data.getString("particles");
        int count = 1;
        float rate = 4;
        int color = -1;
        NbtCompound spec = data.getCompound("particles");
        if (spec != null) {
            id = spec.getString("id");
            rate = spec.getFloat("rate", rate);
            count = spec.getInt("count", 1);
            String c = spec.getString("color");
            if (c != null) {
                try { color = (int) Long.parseLong(c.replace("#", ""), 16) & 0xFFFFFF; }
                catch (NumberFormatException ignored) {}
            }
        }
        if (id == null) return;
        ParticleDefinition def = ParticleDefinition.get(id);
        if (def == null) return;
        // Probabilistic emission: stateless, correct at any call rate.
        if (rand.nextFloat() >= rate * dt) return;
        PENDING.add(new SpawnReq(def, x, y, z, count, color));
    }

    // ------------------------------------------------------------------
    // Simulation (render thread, per frame)
    // ------------------------------------------------------------------

    public static void tick(World world, float dayFactor, float dt) {
        drainQueue();
        if (dt <= 0) return;
        net.openvoxel.engine.light.LightEngine le = net.openvoxel.engine.VoxelEngine.getLightEngine();
        for (int i = 0; i < MAX; i++) {
            if (age[i] <= 0) continue;
            age[i] += dt;
            if (age[i] >= life[i]) { age[i] = 0; continue; }
            vy[i] -= grav[i] * dt;
            float dp = (float) Math.pow(drag[i], dt * 60);
            vx[i] *= dp; vy[i] *= dp; vz[i] *= dp;
            double nx = px[i] + vx[i] * dt;
            double ny = py[i] + vy[i] * dt;
            double nz = pz[i] + vz[i] * dt;
            // Floor collision only (cheap single-point sample): bounce,
            // settle, or (dieOnGround styles like weather) die on contact.
            if (world != null && vy[i] < 0 && (bounce[i] > 0 || dieG[i])) {
                AbstractBlock ab = world.getBlock(
                        (int) Math.floor(nx), (int) Math.floor(ny), (int) Math.floor(nz));
                BlockType t = ab == null ? null
                        : BlockType.fromId(BlockState.typeId(ab.getState()));
                if (t != null && t.isSolid()) {
                    if (dieG[i]) {
                        age[i] = 0; // landed: dead at the surface
                        continue;
                    }
                    ny = py[i];
                    vy[i] = -vy[i] * bounce[i];
                    if (Math.abs(vy[i]) < 0.6f) vy[i] = 0; // settle
                    vx[i] *= 0.7f; vz[i] *= 0.7f;          // ground friction
                }
            }
            px[i] = nx; py[i] = ny; pz[i] = nz;
            // World lighting: same sample the item-drop pass uses, so debris
            // in caves is dark and surface bursts track the day cycle.
            if (le != null && world != null) {
                int bx = (int) Math.floor(px[i]), by = (int) Math.floor(py[i]), bz = (int) Math.floor(pz[i]);
                float sky = le.sampleSkyLight01(world, bx, by, bz, dayFactor);
                float blk = le.sampleBlockLight01(world, bx, by, bz);
                light[i] = Math.max(Math.max(sky, blk), 0.15f);
            } else {
                light[i] = 1f;
            }
        }
    }

    private static void drainQueue() {
        SpawnReq req;
        while ((req = PENDING.poll()) != null) {
            ParticleDefinition d = req.def;
            for (int n = 0; n < req.count; n++) {
                int i = cursor;
                cursor = (cursor + 1) % MAX;
                if (req.direct) {
                    px[i] = req.x; py[i] = req.y; pz[i] = req.z;
                    vx[i] = req.vx; vy[i] = req.vy; vz[i] = req.vz;
                } else {
                    if (req.atPos) {
                        px[i] = req.x; py[i] = req.y; pz[i] = req.z;
                    } else {
                        px[i] = req.x + (rand.nextDouble() * 2 - 1) * d.offX;
                        py[i] = req.y + (rand.nextDouble() * 2 - 1) * d.offY;
                        pz[i] = req.z + (rand.nextDouble() * 2 - 1) * d.offZ;
                    }
                    vx[i] = d.velX + (float) (rand.nextDouble() * 2 - 1) * d.spreadX;
                    vy[i] = d.velY + (float) (rand.nextDouble() * 2 - 1) * d.spreadY;
                    vz[i] = d.velZ + (float) (rand.nextDouble() * 2 - 1) * d.spreadZ;
                }
                age[i] = 1e-6f; // alive (0 is the dead sentinel)
                life[i] = d.lifeMin + (d.lifeMax > d.lifeMin
                        ? rand.nextFloat() * (d.lifeMax - d.lifeMin) : 0);
                if (req.direct) {
                    size[i] = (d.sizeMin + d.sizeMax) * 0.5f * req.sizeScale;
                } else {
                    size[i] = d.sizeMin + (d.sizeMax > d.sizeMin
                            ? rand.nextFloat() * (d.sizeMax - d.sizeMin) : 0);
                }
                shrink[i] = d.shrink;
                grav[i] = d.gravity;
                drag[i] = d.drag;
                bounce[i] = d.bounce;
                dieG[i] = d.dieOnGround;
                str[i] = d.stretch;
                int from = req.colorOverride >= 0 ? req.colorOverride : d.colorFrom;
                float bright = 1f + (rand.nextFloat() * 2 - 1) * d.colorVariation;
                cr[i] = clamp01(((from >> 16) & 0xFF) / 255f * bright);
                cg[i] = clamp01(((from >> 8) & 0xFF) / 255f * bright);
                cb[i] = clamp01((from & 0xFF) / 255f * bright);
                int to = d.colorTo >= 0 ? d.colorTo : from;
                cr2[i] = clamp01(((to >> 16) & 0xFF) / 255f * bright);
                cg2[i] = clamp01(((to >> 8) & 0xFF) / 255f * bright);
                cb2[i] = clamp01((to & 0xFF) / 255f * bright);
                alphaS[i] = d.alphaStart;
                alphaE[i] = d.alphaEnd;
            }
        }
    }

    private static float clamp01(float v) { return v < 0 ? 0 : Math.min(v, 1f); }

    // ------------------------------------------------------------------
    // Rendering (render thread, after the translucent world pass)
    // ------------------------------------------------------------------

    public static void render(Camera camera, Matrix4f projection, Matrix4f view) {
        if (shader == null) init();
        // Camera basis for billboards: the view matrix is rotation-only
        // (world rendering is camera-relative), so its rows are the axes.
        float rx = view.m00(), ry = view.m10(), rz = view.m20();
        float ux = view.m01(), uy = view.m11(), uz = view.m21();
        double cx = camera.getPosition().x;
        double cy = camera.getPosition().y + Camera.EYE_OFFSET; // view matrix is eye-relative
        double cz = camera.getPosition().z;

        int fc = 0;
        FloatBuffer buf = verts;
        buf.clear();
        for (int i = 0; i < MAX; i++) {
            if (age[i] <= 0) continue;
            float t = age[i] / life[i];
            float hs = size[i] * (shrink[i] ? 1f - t : 1f) * 0.5f;
            if (hs <= 0.0005f) continue;
            float r = cr[i] + (cr2[i] - cr[i]) * t;
            float g = cg[i] + (cg2[i] - cg[i]) * t;
            float b = cb[i] + (cb2[i] - cb[i]) * t;
            float li = light[i];
            r *= li; g *= li; b *= li;
            float a = alphaS[i] + (alphaE[i] - alphaS[i]) * t;
            float ox = (float) (px[i] - cx);
            float oy = (float) (py[i] - cy);
            float oz = (float) (pz[i] - cz);
            // Vertical half-extent: camera-up for squares (stretch 1),
            // WORLD-up for stretched streaks (rain stays vertical in the
            // world regardless of view angle). Both terms are 0/hs so the
            // stretch==1 path is bit-identical to the old square quad.
            float cu = str[i] > 1f ? 0f : hs;
            float wu = str[i] > 1f ? hs * str[i] : 0f;
            if (buf.remaining() < 6 * 9) buf = grow(buf);
            fc += 6 * 9;
            // Two triangles, quad corners: (-r,-u) (+r,-u) (+r,+u) / (-r,-u) (+r,+u) (-r,+u)
            buf.put(ox - rx * hs - ux * cu).put(oy - ry * hs - uy * cu - wu).put(oz - rz * hs - uz * cu)
               .put(0f).put(0f).put(r).put(g).put(b).put(a);
            buf.put(ox + rx * hs - ux * cu).put(oy + ry * hs - uy * cu - wu).put(oz + rz * hs - uz * cu)
               .put(1f).put(0f).put(r).put(g).put(b).put(a);
            buf.put(ox + rx * hs + ux * cu).put(oy + ry * hs + uy * cu + wu).put(oz + rz * hs + uz * cu)
               .put(1f).put(1f).put(r).put(g).put(b).put(a);
            buf.put(ox - rx * hs - ux * cu).put(oy - ry * hs - uy * cu - wu).put(oz - rz * hs - uz * cu)
               .put(0f).put(0f).put(r).put(g).put(b).put(a);
            buf.put(ox + rx * hs + ux * cu).put(oy + ry * hs + uy * cu + wu).put(oz + rz * hs + uz * cu)
               .put(1f).put(1f).put(r).put(g).put(b).put(a);
            buf.put(ox - rx * hs + ux * cu).put(oy - ry * hs + uy * cu + wu).put(oz - rz * hs + uz * cu)
               .put(0f).put(1f).put(r).put(g).put(b).put(a);
        }
        if (fc == 0) return;
        verts = buf;
        buf.flip();

        Gfx gfx = Gfx.get();
        shader.use();
        if (matBuffer == null) matBuffer = MemoryUtil.memAllocFloat(16);
        projection.get(matBuffer.clear()); shader.uniformMatrix4("projection", matBuffer);
        view.get(matBuffer.clear());       shader.uniformMatrix4("view", matBuffer);
        shader.uniform1i("uTex", 0);
        shader.uniform1f("uAlphaTest", -1f);
        gfx.bindTexture(whiteTex, 0);
        boolean wasCull = gfx.isCullFaceEnabled();
        boolean wasDepth = gfx.isDepthTestEnabled();
        gfx.setDepthTest(true);
        gfx.setDepthMask(false); // blend over the world, don't occlude later translucents
        gfx.setBlend(true);
        gfx.setCullFace(false);
        gfx.uploadMeshData(mesh, buf, fc);
        gfx.drawMesh(mesh, false);
        gfx.setCullFace(wasCull);
        gfx.setDepthTest(wasDepth);
        gfx.setDepthMask(true);
        gfx.setBlend(false);
    }

    private static FloatBuffer grow(FloatBuffer buf) {
        FloatBuffer bigger = MemoryUtil.memAllocFloat(buf.capacity() * 2);
        buf.flip();
        bigger.put(buf);
        MemoryUtil.memFree(buf);
        verts = bigger;
        return bigger;
    }

    private static void init() {
        shader = new ShaderProgram(ShaderSources.WORLDQUADS_VERT, ShaderSources.WORLDQUADS_FRAG);
        mesh = Gfx.get().createMesh(new int[]{3, 2, 4}, true);
        verts = MemoryUtil.memAllocFloat(MAX * 9);
        ByteBuffer px1 = ByteBuffer.allocateDirect(4).put(new byte[]{-1, -1, -1, -1});
        px1.flip();
        whiteTex = Gfx.get().createTextureRGBA(1, 1, px1, true);
    }

    /** Debug-overlay stat. */
    public static int aliveCount() {
        int n = 0;
        for (int i = 0; i < MAX; i++) if (age[i] > 0) n++;
        return n;
    }
}
