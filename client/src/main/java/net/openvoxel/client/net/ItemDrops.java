package net.openvoxel.client.net;

import net.openvoxel.engine.entity.FallingBlockEntity;
import net.openvoxel.engine.entity.ItemEntity;
import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.lwjgl.opengl.GL11;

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
        /** Render-thread seconds since spawn — drives the spin/bob phase. */
        float age;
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

        // Set up 3D state for immediate-mode drawing (same as FallingBlocks).
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        float[] proj = new float[16];
        projection.get(proj);
        GL11.glLoadMatrixf(proj);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        float[] mv = new float[16];
        view.get(mv);
        GL11.glLoadMatrixf(mv);
        GL11.glEnable(GL11.GL_TEXTURE_2D);

        for (Tracked t : drops.values()) {
            ItemEntity e = t.entity;
            t.age += dt;

            // Same integration as ItemEntity.tick (per-frame dt instead of
            // fixed 20Hz steps — exactly how FallingBlocks predicts). Resting
            // drops don't integrate; the spin/bob below is cosmetic only.
            if (!e.landed) {
                e.velocity.y -= FallingBlockEntity.getGravity() * dt;
                if (e.velocity.y < -FallingBlockEntity.getMaxFallSpeed())
                    e.velocity.y = -FallingBlockEntity.getMaxFallSpeed();
                e.position.x += e.velocity.x * dt;
                e.position.y += e.velocity.y * dt;
                e.position.z += e.velocity.z * dt;

                // Land on the solid block under the feet (server sim's rule).
                if (e.velocity.y <= 0 && world != null) {
                    int bx = (int) Math.floor(e.position.x);
                    int by = (int) Math.floor(e.position.y - 1e-3);
                    int bz = (int) Math.floor(e.position.z);
                    BlockType below = BlockType.fromId(
                            BlockState.typeId(world.getState(bx, by, bz)));
                    if (below.isSolid()) {
                        e.position.y = by + 1;
                        e.velocity.set(0, 0, 0);
                        e.landed = true;
                    }
                }
            }

            float brightness = sampleBrightness(world, lightEngine, dayFactor,
                    e.position.x, e.position.y, e.position.z);

            GL11.glPushMatrix();
            GL11.glTranslatef((float) (e.position.x - camX),
                    (float) (e.position.y - camY),
                    (float) (e.position.z - camZ));
            // MC-style idle animation (client-side cosmetic only): a slow
            // spin + gentle bob once the drop is resting.
            float lift = CUBE_HALF;
            if (e.landed) {
                float phase = (e.entityId & 15) * 0.7f; // desync nearby drops
                GL11.glRotatef(t.age * 90f + phase * 60f, 0f, 1f, 0f);
                lift += (float) Math.sin(t.age * 2f + phase) * 0.05f;
            }
            GL11.glTranslatef(0f, lift, 0f);
            drawStack(e.stack(), CUBE_HALF, QUAD_HALF, brightness);
            GL11.glPopMatrix();
        }
    }

    // ---- shared stack drawing (ground drops + remote held items) ----

    /** Draws one stack at the current matrix origin: block items as a
     *  textured mini cube (the falling-block cube, smaller), anything else
     *  as a flat icon quad. A missing icon texture skips the draw rather
     *  than crashing the frame. Flat items take the stack's RGB color tint
     *  (ItemStack.color, -1 = none) — same rule as ItemSlot.drawStackIcon. */
    static void drawStack(ItemStack stack, float cubeHalf, float quadHalf, float brightness) {
        BlockType block = stack.material().block();
        if (block != null) {
            drawMiniCube(block, cubeHalf, brightness);
        } else {
            Texture tex = itemTexture(stack.material().texturePath());
            if (tex != null) drawFlatItem(tex, quadHalf, brightness, stack.color(-1));
        }
    }

    /** Textured cube centered at the origin (falling-block geometry +
     *  MC face shading, parametrized half-size). Per-face texture binds so
     *  block items look like the block (grass top vs sides); side UVs are
     *  upright (bottom edge -> v=0, matching the chunk mesher — the
     *  falling-block cube this descends from maps them flipped, which a
     *  static mini block can't hide the way a tumbling one does). */
    static void drawMiniCube(BlockType type, float half, float brightness) {
        float h = half;
        // MC directional face shading: top=1.0, bottom=0.5, N/S=0.6, E/W=0.8
        // (same values ChunkMesher.FACE_SHADE bakes into chunk AO).
        face(type, 0, brightness, 1.0f, // Top (+Y)
                -h,  h, -h,   h,  h, -h,   h,  h,  h,  -h,  h,  h);
        face(type, 1, brightness, 0.5f, // Bottom (-Y)
                -h, -h,  h,   h, -h,  h,   h, -h, -h,  -h, -h, -h);
        face(type, 4, brightness, 0.6f, // North (-Z)
                 h, -h, -h,   h,  h, -h,  -h,  h, -h,  -h, -h, -h);
        face(type, 5, brightness, 0.6f, // South (+Z)
                -h, -h,  h,  -h,  h,  h,   h,  h,  h,   h, -h,  h);
        face(type, 2, brightness, 0.8f, // West (-X)
                -h, -h, -h,  -h,  h, -h,  -h,  h,  h,  -h, -h,  h);
        face(type, 3, brightness, 0.8f, // East (+X)
                 h, -h,  h,   h,  h,  h,   h,  h, -h,   h, -h, -h);
    }

    /** One cube face with its own texture bind (face 0..5 per BlockType's
     *  convention; null texture skips just that face). */
    private static void face(BlockType type, int faceIdx, float brightness, float shade,
                             float x1, float y1, float z1,
                             float x2, float y2, float z2,
                             float x3, float y3, float z3,
                             float x4, float y4, float z4) {
        Texture tex = type.getTextureForFace(faceIdx);
        if (tex == null) tex = type.getTextureForFace(0);
        if (tex == null) return;
        tex.bind();
        float v = brightness * shade;
        GL11.glColor4f(v, v, v, 1f);
        GL11.glBegin(GL11.GL_QUADS);
        if (faceIdx <= 1) {
            // Top/bottom: the falling-block cube's mapping (texture top edge
            // toward -Z); rotation on a horizontal face reads fine.
            GL11.glTexCoord2f(0, 1); GL11.glVertex3f(x1, y1, z1);
            GL11.glTexCoord2f(0, 0); GL11.glVertex3f(x2, y2, z2);
            GL11.glTexCoord2f(1, 0); GL11.glVertex3f(x3, y3, z3);
            GL11.glTexCoord2f(1, 1); GL11.glVertex3f(x4, y4, z4);
        } else {
            // Sides: upright — bottom edge v=0, top edge v=1 (chunk mesher's
            // convention; v=1 samples the image's top row in this engine).
            GL11.glTexCoord2f(0, 0); GL11.glVertex3f(x1, y1, z1);
            GL11.glTexCoord2f(0, 1); GL11.glVertex3f(x2, y2, z2);
            GL11.glTexCoord2f(1, 1); GL11.glVertex3f(x3, y3, z3);
            GL11.glTexCoord2f(1, 0); GL11.glVertex3f(x4, y4, z4);
        }
        GL11.glEnd();
    }

    /** Flat item icon: a vertical textured card in the local XY plane,
     *  drawn both windings (unmirrored from behind) with alpha cutout —
     *  icons carry transparent edges. rgb < 0 means no color tint. */
    static void drawFlatItem(Texture tex, float half, float brightness, int rgb) {
        boolean wasCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        if (wasCull) GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.5f);
        tex.bind();
        float r = 1f, g = 1f, b = 1f;
        if (rgb >= 0) {
            r = ((rgb >> 16) & 0xFF) / 255f;
            g = ((rgb >> 8) & 0xFF) / 255f;
            b = (rgb & 0xFF) / 255f;
        }
        GL11.glColor4f(brightness * r, brightness * g, brightness * b, 1f);
        float h = half;
        GL11.glBegin(GL11.GL_QUADS);
        // Front (seen from +Z): bottom edge v=0, top edge v=1 — upright.
        GL11.glTexCoord2f(0, 0); GL11.glVertex3f(-h, -h, 0);
        GL11.glTexCoord2f(1, 0); GL11.glVertex3f( h, -h, 0);
        GL11.glTexCoord2f(1, 1); GL11.glVertex3f( h,  h, 0);
        GL11.glTexCoord2f(0, 1); GL11.glVertex3f(-h,  h, 0);
        // Back (seen from -Z), UVs swapped so the icon isn't mirrored.
        GL11.glTexCoord2f(0, 0); GL11.glVertex3f( h, -h, 0);
        GL11.glTexCoord2f(1, 0); GL11.glVertex3f(-h, -h, 0);
        GL11.glTexCoord2f(1, 1); GL11.glVertex3f(-h,  h, 0);
        GL11.glTexCoord2f(0, 1); GL11.glVertex3f( h,  h, 0);
        GL11.glEnd();
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        if (wasCull) GL11.glEnable(GL11.GL_CULL_FACE);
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
