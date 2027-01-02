package net.openvoxel.client.net;

import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.character.PlayerRenderer;
import net.openvoxel.engine.entity.DebugEntity;
import net.openvoxel.engine.entity.EntityType;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.world.World;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;

import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Client-side view of the server's debug NPCs (ENTITY_SPAWN type DEBUG).
 * Each one is a player-model entity that stands still; it is added to the
 * world so the local player's physics collides with its hitbox.
 */
public final class DebugEntities extends ClientEntityManager<DebugEntity> {

    public DebugEntities() { super(EntityType.DEBUG, DebugEntity.class); }

    private static final class Tracked {
        final DebugEntity entity;
        final PlayerRenderer renderer = new PlayerRenderer();
        Tracked(DebugEntity e) { this.entity = e; }
    }

    private final Map<Integer, Tracked> entities = new ConcurrentHashMap<>();
    private final Queue<PlayerRenderer> disposeQueue = new ConcurrentLinkedQueue<>();
    private World world;

    public void attachWorld(World w) {
        this.world = w;
        if (w != null) for (Tracked t : entities.values()) w.addEntity(t.entity);
    }

    public void detachWorld() {
        if (world != null) {
            for (Tracked t : entities.values()) world.removeEntity(t.entity.entityId);
        }
        world = null;
    }

    @Override protected void onSpawn(DebugEntity e) {
        if (e == null) return;
        entities.put(e.entityId, new Tracked(e));
        if (world != null) world.addEntity(e);
    }

    @Override
    public void onRemove(int entityId) {
        Tracked t = entities.remove(entityId);
        if (t == null) return;
        if (world != null) world.removeEntity(entityId);
        disposeQueue.add(t.renderer);
    }

    public DebugEntity getEntity(int entityId) {
        Tracked t = entities.get(entityId);
        return t != null ? t.entity : null;
    }

    @Override
    public void clear() {
        for (Tracked t : entities.values()) {
            if (world != null) world.removeEntity(t.entity.entityId);
            t.renderer.dispose();
        }
        entities.clear();
    }

    @Override
    public void render(float dt, Matrix4f projection, Matrix4f view) {
        for (PlayerRenderer r; (r = disposeQueue.poll()) != null;) r.dispose();
        if (entities.isEmpty()) return;
        Vector3d cam = VoxelEngine.getEngine().getCamera().getPosition();
        double camX = cam.x, camY = cam.y + Camera.EYE_OFFSET, camZ = cam.z;
        for (Tracked t : entities.values()) {
            DebugEntity e = t.entity;
            t.renderer.render(new Vector3f((float) (e.position.x - camX),
                            (float) (e.position.y - camY),
                            (float) (e.position.z - camZ)),
                    e.position.x, e.position.y, e.position.z,
                    e.yaw, 0f, 0f,
                    0f, 0f, PlayerRenderer.POSE_NORMAL, (float) e.scale, projection, view);
        }
    }
}
