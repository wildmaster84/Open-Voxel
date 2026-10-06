package game.net;

import engine.entity.FallingBlockEntity;
import engine.rendering.Texture;
import engine.world.block.BlockState;
import engine.world.block.BlockType;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client-side falling-block entity tracking + rendering. Spawned by
 * ENTITY_SPAWN (net thread), animated with local gravity prediction,
 * removed by ENTITY_REMOVE. Draws a textured cube at the interpolated
 * position each frame.
 */
public final class FallingBlocks {
    private final Map<Integer, Tracked> entities = new ConcurrentHashMap<>();

    private static final class Tracked {
        final FallingBlockEntity entity;
        float elapsed; // seconds since spawn
        Tracked(FallingBlockEntity e) { this.entity = e; }
    }

    /** Net-thread: server spawned a falling block. */
    public void onSpawn(int entityId, float x, float y, float z, long blockState) {
        FallingBlockEntity e = new FallingBlockEntity(blockState);
        e.entityId = entityId;
        e.position.set(x, y, z);
        entities.put(entityId, new Tracked(e));
    }

    /** Net-thread: entity landed (BLOCK_UPDATE follows). */
    public void onRemove(int entityId) {
        entities.remove(entityId);
    }

    public void clear() { entities.clear(); }

    /** Render-thread: animate + draw all falling blocks. Call once per frame. */
    public void render(float dt, Matrix4f projection, Matrix4f view) {
        if (entities.isEmpty()) return;

        // Sample lighting once per frame (same formula the chunk shader uses).
        engine.world.World world = engine.VoxelEngine.getEngine().getWorld();
        engine.light.LightEngine lightEngine = engine.VoxelEngine.getLightEngine();
        float dayFactor = engine.VoxelEngine.getEngine().getRenderer() != null
                ? engine.VoxelEngine.getEngine().getRenderer().getDayFactor() : 1f;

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
            t.elapsed += dt;
            float cy = t.entity.predictedY(t.elapsed);

            // Light at the entity's current position.
            int bx = (int) Math.floor(t.entity.position.x);
            int by = (int) Math.floor(cy);
            int bz = (int) Math.floor(t.entity.position.z);
            float sky = 0f, block = 0f;
            if (world != null && lightEngine != null) {
                sky = lightEngine.sampleSkyLight01(world, bx, by, bz, dayFactor);
                block = lightEngine.sampleBlockLight01(world, bx, by, bz);
            }
            float brightness = Math.max(sky, block);
            // Match the shader: never fully black.
            brightness = Math.max(brightness, 0.15f);

            drawCube(t.entity.blockState,
                    t.entity.position.x, cy, t.entity.position.z, brightness);
        }
    }

    /** Draw a 1x1x1 textured cube centered at (x, y, z). */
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
