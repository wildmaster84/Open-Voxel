package net.openvoxel.client.net;

import net.openvoxel.engine.entity.FallingBlockEntity;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.lwjgl.opengl.GL11;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.light.LightEngine;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.world.World;

/**
 * Client-side falling-block entity tracking + rendering. Spawned by
 * ENTITY_SPAWN (net thread), animated by integrating the same deterministic
 * trajectory the server sim runs (constant horizontal velocity, gravity on
 * Y with terminal cap), course-corrected by ENTITY_VELOCITY, removed by
 * ENTITY_REMOVE. All drawing is camera-relative: the view matrix carries
 * no translation (f64 world positions), so vertices are emitted as
 * (entityPos - cameraPos) in f32.
 */
public final class FallingBlocks {
    private final Map<Integer, Tracked> entities = new ConcurrentHashMap<>();

    private static final class Tracked {
        final FallingBlockEntity entity;
        Tracked(FallingBlockEntity e) { this.entity = e; }
    }

    /** Net-thread: server spawned a falling block (with initial velocity). */
    public void onSpawn(int entityId, double x, double y, double z,
                        double vx, double vy, double vz, long blockState) {
        FallingBlockEntity e = new FallingBlockEntity(blockState);
        e.entityId = entityId;
        e.position.set(x, y, z);
        e.velocity.set(vx, vy, vz);
        entities.put(entityId, new Tracked(e));
    }

    /** Net-thread: mid-flight velocity change (thrown entities). The local
     *  integration continues from wherever it had already drifted to — the
     *  landing correction (ENTITY_REMOVE + BLOCK_UPDATE) snaps any drift. */
    public void onVelocity(int entityId, double vx, double vy, double vz) {
        Tracked t = entities.get(entityId);
        if (t != null) t.entity.velocity.set(vx, vy, vz);
    }

    /** Net-thread: entity landed (BLOCK_UPDATE follows). */
    public void onRemove(int entityId) {
        entities.remove(entityId);
    }

    /** Live lookup (ride targets): null when the entity is gone/unknown. */
    public FallingBlockEntity getEntity(int entityId) {
        Tracked t = entities.get(entityId);
        return t != null ? t.entity : null;
    }

    public void clear() { entities.clear(); }

    /** Render-thread: animate + draw all falling blocks. Call once per frame. */
    public void render(float dt, Matrix4f projection, Matrix4f view) {
        if (entities.isEmpty()) return;

        // Sample lighting once per frame (same formula the chunk shader uses).
        World world = VoxelEngine.getEngine().getWorld();
        LightEngine lightEngine = VoxelEngine.getLightEngine();
        float dayFactor = VoxelEngine.getEngine().getRenderer() != null
                ? VoxelEngine.getEngine().getRenderer().getDayFactor() : 1f;
        Vector3d cam = VoxelEngine.getEngine().getCamera().getPosition();
        double camX = cam.x, camY = cam.y + Camera.EYE_OFFSET, camZ = cam.z;

        // Set up 3D state for immediate-mode cube drawing.
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        float[] proj = new float[16];
        projection.get(proj);
        GL11.glLoadMatrixf(proj);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        float[] mv = new float[16];
        view.get(mv);
        GL11.glLoadMatrixf(mv);

        for (Tracked t : entities.values()) {
            // Same integration as FallingBlockEntity.tick (per-frame dt
            // instead of fixed 20Hz steps — landing snaps the difference).
            FallingBlockEntity e = t.entity;
            e.velocity.y -= FallingBlockEntity.getGravity() * dt;
            if (e.velocity.y < -FallingBlockEntity.getMaxFallSpeed())
                e.velocity.y = -FallingBlockEntity.getMaxFallSpeed();
            e.position.x += e.velocity.x * dt;
            e.position.y += e.velocity.y * dt;
            e.position.z += e.velocity.z * dt;

            // Light at the entity's current position.
            int bx = (int) Math.floor(e.position.x);
            int by = (int) Math.floor(e.position.y);
            int bz = (int) Math.floor(e.position.z);
            float sky = 0f, block = 0f;
            if (world != null && lightEngine != null) {
                sky = lightEngine.sampleSkyLight01(world, bx, by, bz, dayFactor);
                block = lightEngine.sampleBlockLight01(world, bx, by, bz);
            }
            float brightness = Math.max(sky, block);
            // Match the shader: never fully black.
            brightness = Math.max(brightness, 0.15f);

            drawCube(e.blockState,
                    (float) (e.position.x - camX),
                    (float) (e.position.y - camY),
                    (float) (e.position.z - camZ), brightness);
        }
    }

    /** Draw a 1x1x1 textured cube centered at (x, y, z), camera-relative. */
    private void drawCube(long state, float x, float y, float z, float brightness) {
        BlockType type = BlockType.fromId(BlockState.typeId(state));
        Texture tex = type.getTextureForFace(0, state);
        tex.bind();

        float h = 0.5f; // half-size
        GL11.glBegin(GL11.GL_QUADS);

        // MC directional face shading: top=1.0, bottom=0.5, N/S=0.6, E/W=0.8
        // (same values ChunkMesher.FACE_SHADE bakes into chunk AO).
        setColor(brightness, 1.0f); // Top (+Y)
        quad(x - h, y + h, z - h,  x + h, y + h, z - h,  x + h, y + h, z + h,  x - h, y + h, z + h);
        setColor(brightness, 0.5f); // Bottom (-Y)
        quad(x - h, y - h, z + h,  x + h, y - h, z + h,  x + h, y - h, z - h,  x - h, y - h, z - h);
        setColor(brightness, 0.6f); // North (-Z)
        quad(x + h, y - h, z - h,  x + h, y + h, z - h,  x - h, y + h, z - h,  x - h, y - h, z - h);
        setColor(brightness, 0.6f); // South (+Z)
        quad(x - h, y - h, z + h,  x - h, y + h, z + h,  x + h, y + h, z + h,  x + h, y - h, z + h);
        setColor(brightness, 0.8f); // West (-X)
        quad(x - h, y - h, z - h,  x - h, y + h, z - h,  x - h, y + h, z + h,  x - h, y - h, z + h);
        setColor(brightness, 0.8f); // East (+X)
        quad(x + h, y - h, z + h,  x + h, y + h, z + h,  x + h, y + h, z - h,  x + h, y - h, z - h);

        GL11.glEnd();
    }

    private void setColor(float brightness, float faceShade) {
        float v = brightness * faceShade;
        GL11.glColor4f(v, v, v, 1f);
    }

    /** One quad with unit UV mapping (each face shows the full texture). */
    private void quad(float x1, float y1, float z1,
                      float x2, float y2, float z2,
                      float x3, float y3, float z3,
                      float x4, float y4, float z4) {
        GL11.glTexCoord2f(0, 1); GL11.glVertex3f(x1, y1, z1);
        GL11.glTexCoord2f(0, 0); GL11.glVertex3f(x2, y2, z2);
        GL11.glTexCoord2f(1, 0); GL11.glVertex3f(x3, y3, z3);
        GL11.glTexCoord2f(1, 1); GL11.glVertex3f(x4, y4, z4);
    }
}
