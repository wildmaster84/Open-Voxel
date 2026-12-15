package net.openvoxel.client.net;

import net.openvoxel.engine.entity.FallingBlockEntity;
import net.openvoxel.engine.entity.Entity;
import net.openvoxel.engine.entity.ItemEntity;
import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.rendering.WorldQuads;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3d;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.light.LightEngine;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.world.World;

/**
 * Client-side ground-drop (item entity) tracking + rendering. Spawned by
 * ENTITY_SPAWN type 2 (net thread), animated by integrating the same
 * deterministic trajectory the server sim runs (constant horizontal
 * velocity, gravity on Y with terminal cap — identical to falling blocks),
 * removed by ENTITY_REMOVE (pickup/merge/despawn). All drawing is
 * camera-relative: the view matrix carries no translation (f64 world
 * positions), so vertices are emitted as (entityPos - cameraPos) in f32.
 *
 * Unlike falling blocks a drop is NOT removed when it lands — it rests.
 * Landing is predicted client-side with the same rule the sim uses: while
 * moving down, the block under the entity's feet going solid ends the fall
 * (feet snap to the block top). Unloaded chunks read as AIR, so a drop
 * over unloaded ground keeps falling until the server removes it — the
 * same tolerance FallingBlocks has for its own drift.
 */
public final class ItemDrops {
    private final Map<Integer, Tracked> drops = new ConcurrentHashMap<>();

    /** Mini-block scale: 1/4 of a full block (MC ground items). */
    private static final float CUBE_HALF = 0.125f;
    /** Flat-item icon half-size on the ground (slightly larger than cubes,
     *  reads better — MC flat items look bigger than block items). */
    private static final float QUAD_HALF = 0.15f;

    private static final class Tracked {
        final ItemEntity entity;
        /** Render-thread seconds since the drop came to REST. The idle spin
         *  and bob phase from here, not from spawn: gating a spawn-based age
         *  behind the resting check made the spin jump from 0 to age*90 on
         *  the landing frame, so a thrown item snapped to a random angle the
         *  instant it touched down. */
        float restAge;
        Tracked(ItemEntity e) { this.entity = e; }
    }

    /** Net-thread: server spawned a ground drop (with initial toss velocity). */
    public void onSpawn(int entityId, double x, double y, double z,
                        double vx, double vy, double vz, ItemStack stack) {
        if (stack == null) return; // unknown material on the wire — nothing to show
        ItemEntity e = new ItemEntity(stack);
        e.entityId = entityId;
        e.position.set(x, y, z);
        e.velocity.set(vx, vy, vz);
        drops.put(entityId, new Tracked(e));
    }

    /** Net-thread: mid-flight velocity change (re-toss). Also un-lands:
     *  a landed drop that gets flung integrates again from the push. */
    public void onVelocity(int entityId, double vx, double vy, double vz) {
        Tracked t = drops.get(entityId);
        if (t != null) {
            t.entity.velocity.set(vx, vy, vz);
            t.entity.landed = false;
        }
    }

    /** Net-thread: drop picked up / merged / despawned. */
    public void onRemove(int entityId) {
        drops.remove(entityId);
    }

    public void clear() { drops.clear(); }

    /** Render-thread: animate + draw all drops. Call once per frame. */
    public void render(float dt, Matrix4f projection, Matrix4f view) {
        if (drops.isEmpty()) return;

        // Sample lighting once per frame (same formula the chunk shader uses).
        World world = VoxelEngine.getEngine().getWorld();
        LightEngine lightEngine = VoxelEngine.getLightEngine();
        float dayFactor = VoxelEngine.getEngine().getRenderer() != null
                ? VoxelEngine.getEngine().getRenderer().getDayFactor() : 1f;
        Vector3d cam = VoxelEngine.getEngine().getCamera().getPosition();
        double camX = cam.x, camY = cam.y + Camera.EYE_OFFSET, camZ = cam.z;

        WorldQuads.begin(projection, view);

        for (Tracked t : drops.values()) {
            ItemEntity e = t.entity;

            // Same integration as ItemEntity.tick (per-frame dt instead of
            // fixed 20Hz steps — exactly how FallingBlocks predicts). Resting
            // drops don't integrate; the spin/bob below is cosmetic only.
            // The entity's own shared integration (per-frame dt instead of
            // fixed 20Hz steps - exactly how FallingBlocks predicts). It
            // carries the liquid float and the solid landing rule, so the
            // client predicts the same rest position the server sim lands on.
            // Resting drops don't integrate; the spin/bob below is cosmetic.
            e.integrate(world, dt);

            float brightness = sampleBrightness(world, lightEngine, dayFactor,
                    e.position.x, e.position.y, e.position.z);

            // NBT-attached particles: a stack whose data carries a "particles"
            // tag emits its style while the drop exists (stateless call —
            // the engine rate-limits by dt).
            net.openvoxel.engine.particles.ParticleEngine.ambientFromNbt(
                    e.stack().data(), e.position.x, e.position.y + 0.3, e.position.z, dt);
            // NBT-attached sounds, same contract: a "sounds" tag plays the
            // def while the drop exists (rate-based, or one loop per drop).
            net.openvoxel.engine.audio.SoundEngine.ambientFromNbt(
                    e.stack().data(), "drop:" + e.entityId,
                    e.position.x, e.position.y + 0.3, e.position.z, dt);

            // MC-style idle animation (client-side cosmetic only): a slow
            // spin + gentle bob once the drop is resting.
            float lift = CUBE_HALF;
            float spin = 0f;
            // At rest either way: on the ground, or held still by the water.
            if (e.landed || e.floatState == Entity.FLOAT_RESTING) {
                t.restAge += dt;
                // Desync nearby drops by RATE, not by a constant offset: an
                // additive phase is itself a step at restAge=0, which would
                // reintroduce the same snap. Rate keeps spin/bob at exactly
                // 0 on the landing frame, so the animation starts continuous.
                float phase = (e.entityId & 15) * 0.7f;
                spin = t.restAge * (90f + phase * 6f);
                lift += (float) Math.sin(t.restAge * (2f + phase * 0.1f)) * 0.05f;
            } else {
                t.restAge = 0f;
            }
            // The old GL stack: translate(pos) * rotateY(spin) * translate(lift).
            TMP_MAT.identity()
                    .translate((float) (e.position.x - camX),
                            (float) (e.position.y - camY),
                            (float) (e.position.z - camZ))
                    .rotateY((float) Math.toRadians(spin))
                    .translate(0f, lift, 0f);
            drawStack(e.stack(), CUBE_HALF, QUAD_HALF, brightness, TMP_MAT);
        }
        WorldQuads.end();
    }

    // ---- shared stack drawing (ground drops + remote held items) ----

    /** Draws one stack at the current matrix origin: block items as a
     *  textured mini cube (the falling-block cube, smaller), anything else
     *  as a flat icon quad. A missing icon texture skips the draw rather
     *  than crashing the frame. Flat items take the stack's RGB color tint
     *  (ItemStack.color, -1 = none) — same rule as ItemSlot.drawStackIcon. */
    static void drawStack(ItemStack stack, float cubeHalf, float quadHalf, float brightness,
                          Matrix4f m) {
        BlockType block = stack.material().block();
        if (block != null) {
            drawMiniCube(block, cubeHalf, brightness, m);
        } else {
            Texture tex = itemTexture(stack.material().texturePath());
            if (tex != null) drawFlatItem(tex, quadHalf, brightness, stack.color(-1), m);
        }
    }

    /** Textured cube centered at the origin (falling-block geometry +
     *  MC face shading, parametrized half-size). Per-face texture binds so
     *  block items look like the block (grass top vs sides); side UVs are
     *  upright (bottom edge -> v=0, matching the chunk mesher — the
     *  falling-block cube this descends from maps them flipped, which a
     *  static mini block can't hide the way a tumbling one does). */
    static void drawMiniCube(BlockType type, float half, float brightness, Matrix4f m) {
        float h = half;
        // MC directional face shading: top=1.0, bottom=0.5, N/S=0.6, E/W=0.8
        // (same values ChunkMesher.FACE_SHADE bakes into chunk AO).
        face(type, 0, brightness, 1.0f, m, // Top (+Y)
                -h,  h, -h,   h,  h, -h,   h,  h,  h,  -h,  h,  h);
        face(type, 1, brightness, 0.5f, m, // Bottom (-Y)
                -h, -h,  h,   h, -h,  h,   h, -h, -h,  -h, -h, -h);
        face(type, 4, brightness, 0.6f, m, // North (-Z)
                 h, -h, -h,   h,  h, -h,  -h,  h, -h,  -h, -h, -h);
        face(type, 5, brightness, 0.6f, m, // South (+Z)
                -h, -h,  h,  -h,  h,  h,   h,  h,  h,   h, -h,  h);
        face(type, 2, brightness, 0.8f, m, // West (-X)
                -h, -h, -h,  -h,  h, -h,  -h,  h,  h,  -h, -h,  h);
        face(type, 3, brightness, 0.8f, m, // East (+X)
                 h, -h,  h,   h,  h,  h,   h,  h, -h,   h, -h, -h);
    }

    /** One cube face with its own texture bind (face 0..5 per BlockType's
     *  convention; null texture skips just that face). Corners are local
     *  space, transformed by m into camera-relative world space. */
    private static void face(BlockType type, int faceIdx, float brightness, float shade, Matrix4f m,
                             float x1, float y1, float z1,
                             float x2, float y2, float z2,
                             float x3, float y3, float z3,
                             float x4, float y4, float z4) {
        Texture tex = type.getTextureForFace(faceIdx);
        if (tex == null) tex = type.getTextureForFace(0);
        if (tex == null) return;
        corner(m, x1, y1, z1, C, 0);
        corner(m, x2, y2, z2, C, 3);
        corner(m, x3, y3, z3, C, 6);
        corner(m, x4, y4, z4, C, 9);
        float v = brightness * shade;
        if (faceIdx <= 1) {
            // Top/bottom: the falling-block cube's mapping (texture top edge
            // toward -Z); rotation on a horizontal face reads fine.
            UV_TB[0] = 0; UV_TB[1] = 1;
            UV_TB[2] = 0; UV_TB[3] = 0;
            UV_TB[4] = 1; UV_TB[5] = 0;
            UV_TB[6] = 1; UV_TB[7] = 1;
        } else {
            // Sides: upright — bottom edge v=0, top edge v=1 (chunk mesher's
            // convention; v=1 samples the image's top row in this engine).
            UV_TB[0] = 0; UV_TB[1] = 0;
            UV_TB[2] = 0; UV_TB[3] = 1;
            UV_TB[4] = 1; UV_TB[5] = 1;
            UV_TB[6] = 1; UV_TB[7] = 0;
        }
        WorldQuads.quad(tex, C, UV_TB, v, v, v, 1f, false);
    }

    /** Flat item icon: a vertical textured card in the local XY plane,
     *  drawn both windings (unmirrored from behind) with alpha cutout —
     *  icons carry transparent edges. rgb < 0 means no color tint. */
    static void drawFlatItem(Texture tex, float half, float brightness, int rgb, Matrix4f m) {
        float r = 1f, g = 1f, b = 1f;
        if (rgb >= 0) {
            r = ((rgb >> 16) & 0xFF) / 255f;
            g = ((rgb >> 8) & 0xFF) / 255f;
            b = (rgb & 0xFF) / 255f;
        }
        float h = half;
        // Front (seen from +Z): bottom edge v=0, top edge v=1 — upright.
        corner(m, -h, -h, 0, C, 0);
        corner(m,  h, -h, 0, C, 3);
        corner(m,  h,  h, 0, C, 6);
        corner(m, -h,  h, 0, C, 9);
        UV_FLAT[0] = 0; UV_FLAT[1] = 0;
        UV_FLAT[2] = 1; UV_FLAT[3] = 0;
        UV_FLAT[4] = 1; UV_FLAT[5] = 1;
        UV_FLAT[6] = 0; UV_FLAT[7] = 1;
        WorldQuads.quad(tex, C, UV_FLAT, brightness * r, brightness * g, brightness * b, 1f, true);
        // Back (seen from -Z), UVs swapped so the icon isn't mirrored.
        corner(m,  h, -h, 0, C, 0);
        corner(m, -h, -h, 0, C, 3);
        corner(m, -h,  h, 0, C, 6);
        corner(m,  h,  h, 0, C, 9);
        WorldQuads.quad(tex, C, UV_FLAT, brightness * r, brightness * g, brightness * b, 1f, true);
    }

    // ---- shared scratch (render thread only) ----
    private static final Matrix4f TMP_MAT = new Matrix4f();
    private static final Vector3f TMP_VEC = new Vector3f();
    private static final float[] C = new float[12];
    private static final float[] UV_TB = new float[8];
    private static final float[] UV_FLAT = new float[8];

    /** Transforms one local-space corner into camera-relative world
     *  space — the JOML replacement for the old GL matrix stack. */
    private static void corner(Matrix4f m, float x, float y, float z, float[] out, int i) {
        TMP_VEC.set(x, y, z);
        m.transformPosition(TMP_VEC);
        out[i] = TMP_VEC.x;
        out[i + 1] = TMP_VEC.y;
        out[i + 2] = TMP_VEC.z;
    }

    /** FallingBlocks' light formula, shared by the drop + held-item passes:
     *  max(sky, block) at the position, floored so nothing renders black. */
    static float sampleBrightness(World world, LightEngine lightEngine, float dayFactor,
                                  double x, double y, double z) {
        int bx = (int) Math.floor(x);
        int by = (int) Math.floor(y);
        int bz = (int) Math.floor(z);
        float sky = 0f, block = 0f;
        if (world != null && lightEngine != null) {
            sky = lightEngine.sampleSkyLight01(world, bx, by, bz, dayFactor);
            block = lightEngine.sampleBlockLight01(world, bx, by, bz);
        }
        return Math.max(Math.max(sky, block), 0.15f);
    }

    // ---- item icon textures ----
    // Path -> shared Texture (the Image widget's CACHE pattern: item paths
    // are few and classpath-resident, so a plain map is fine and textures
    // survive world exits — renderer cleanup only frees BlockType's).
    private static final Map<String, Texture> ITEM_TEXTURES = new ConcurrentHashMap<>();
    /** Paths that failed to decode — cached so a missing icon doesn't
     *  rethrow (and respawn the log) every frame. */
    private static final Set<String> FAILED_TEXTURES = ConcurrentHashMap.newKeySet();

    /** Icon texture for a material's texturePath; null when absent/unloadable. */
    static Texture itemTexture(String path) {
        if (path == null || FAILED_TEXTURES.contains(path)) return null;
        Texture t = ITEM_TEXTURES.get(path);
        if (t != null) return t;
        try {
            // Texture resolves ./, classpath, then ./src/main and decodes
            // without GL — the GL upload happens on first bind() here.
            t = new Texture(path);
        } catch (RuntimeException e) {
            FAILED_TEXTURES.add(path);
            System.out.println("[items] no icon texture '" + path + "': " + e.getMessage());
            return null;
        }
        Texture prev = ITEM_TEXTURES.putIfAbsent(path, t);
        return prev != null ? prev : t;
    }
}
