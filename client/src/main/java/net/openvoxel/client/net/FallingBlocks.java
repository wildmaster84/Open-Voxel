package net.openvoxel.client.net;

import net.openvoxel.engine.entity.FallingBlockEntity;
import net.openvoxel.engine.entity.EntityType;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.rendering.WorldQuads;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;
import org.joml.Matrix4f;
import org.joml.Vector3d;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.light.LightEngine;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.Block;

public final class FallingBlocks extends ClientEntityManager<FallingBlockEntity> {
    private final Map<Integer, Tracked> entities = new ConcurrentHashMap<>();

    public FallingBlocks() { super(EntityType.FALLING_BLOCK, FallingBlockEntity.class); }

    private static final class Tracked {
        final FallingBlockEntity entity;
        Tracked(FallingBlockEntity e) { this.entity = e; }
    }

    @Override protected void onSpawn(FallingBlockEntity e) {
        if (e == null) return;
        entities.put(e.entityId, new Tracked(e));
    }

    @Override
    public void onVelocity(int entityId, double vx, double vy, double vz) {
        Tracked t = entities.get(entityId);
        if (t != null) t.entity.velocity.set(vx, vy, vz);
    }

    @Override
    public void onRemove(int entityId) {
        entities.remove(entityId);
    }

    public FallingBlockEntity getEntity(int entityId) {
        Tracked t = entities.get(entityId);
        return t != null ? t.entity : null;
    }

    @Override
    public void clear() { entities.clear(); }

    @Override
    public void render(float dt, Matrix4f projection, Matrix4f view) {
        if (entities.isEmpty()) return;

        World world = VoxelEngine.getEngine().getWorld();
        LightEngine lightEngine = VoxelEngine.getLightEngine();
        float dayFactor = VoxelEngine.getEngine().getRenderer() != null
                ? VoxelEngine.getEngine().getRenderer().getDayFactor() : 1f;
        Vector3d cam = VoxelEngine.getEngine().getCamera().getPosition();
        double camX = cam.x, camY = cam.y + Camera.EYE_OFFSET, camZ = cam.z;

        WorldQuads.begin(projection, view);

        for (Tracked t : entities.values()) {
            FallingBlockEntity e = t.entity;
            e.velocity.y -= FallingBlockEntity.getGravity() * dt;
            if (e.velocity.y < -FallingBlockEntity.getMaxFallSpeed())
                e.velocity.y = -FallingBlockEntity.getMaxFallSpeed();
            e.position.x += e.velocity.x * dt;
            e.position.y += e.velocity.y * dt;
            e.position.z += e.velocity.z * dt;

            int bx = (int) Math.floor(e.position.x);
            int by = (int) Math.floor(e.position.y);
            int bz = (int) Math.floor(e.position.z);
            float sky = 0f, block = 0f;
            if (world != null && lightEngine != null) {
                sky = lightEngine.sampleSkyLight01(world, bx, by, bz, dayFactor);
                block = lightEngine.sampleBlockLight01(world, bx, by, bz);
            }
            float brightness = Math.max(sky, block);
            brightness = Math.max(brightness, 0.15f);

            drawCube(e.blockState,
                    (float) (e.position.x - camX),
                    (float) (e.position.y - camY),
                    (float) (e.position.z - camZ), brightness);
        }
        WorldQuads.end();
    }

    private void drawCube(long state, float x, float y, float z, float brightness) {
        Block type = BlockRegistry.byId(BlockState.typeId(state));
        Texture tex = type.getTextureForFace(0, state);
        if (tex == null) return;

        float h = 0.5f; // half-size

        face(tex, brightness, 1.0f, // Top (+Y)
                x - h, y + h, z - h,  x + h, y + h, z - h,  x + h, y + h, z + h,  x - h, y + h, z + h);
        face(tex, brightness, 0.5f, // Bottom (-Y)
                x - h, y - h, z + h,  x + h, y - h, z + h,  x + h, y - h, z - h,  x - h, y - h, z - h);
        face(tex, brightness, 0.6f, // North (-Z)
                x + h, y - h, z - h,  x + h, y + h, z - h,  x - h, y + h, z - h,  x - h, y - h, z - h);
        face(tex, brightness, 0.6f, // South (+Z)
                x - h, y - h, z + h,  x - h, y + h, z + h,  x + h, y + h, z + h,  x + h, y - h, z + h);
        face(tex, brightness, 0.8f, // West (-X)
                x - h, y - h, z - h,  x - h, y + h, z - h,  x - h, y + h, z + h,  x - h, y - h, z + h);
        face(tex, brightness, 0.8f, // East (+X)
                x + h, y - h, z + h,  x + h, y + h, z + h,  x + h, y + h, z - h,  x + h, y - h, z - h);
    }

    private static final float[] C = new float[12];
    private static final float[] UV_FULL = {0, 1, 0, 0, 1, 0, 1, 1};

    private static void face(Texture tex, float brightness, float faceShade,
                             float x1, float y1, float z1,
                             float x2, float y2, float z2,
                             float x3, float y3, float z3,
                             float x4, float y4, float z4) {
        C[0] = x1; C[1] = y1; C[2] = z1;
        C[3] = x2; C[4] = y2; C[5] = z2;
        C[6] = x3; C[7] = y3; C[8] = z3;
        C[9] = x4; C[10] = y4; C[11] = z4;
        float v = brightness * faceShade;
        WorldQuads.quad(tex, C, UV_FULL, v, v, v, 1f, false);
    }
}
