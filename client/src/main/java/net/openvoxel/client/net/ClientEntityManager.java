package net.openvoxel.client.net;

import net.openvoxel.engine.entity.Entity;
import net.openvoxel.engine.entity.EntityType;
import org.joml.Matrix4f;

public abstract class ClientEntityManager<E extends Entity> {

    private final EntityType type;
    private final Class<E> entityClass;

    protected ClientEntityManager(EntityType type, Class<E> entityClass) {
        this.type = type;
        this.entityClass = entityClass;
    }

    public final EntityType type() { return type; }

    public final void spawn(Entity e) {
        onSpawn(entityClass.cast(e));
    }

    protected abstract void onSpawn(E e);

    public void onVelocity(int entityId, double vx, double vy, double vz) {}

    public void onRemove(int entityId) {}

    public void clear() {}

    public void render(float dt, Matrix4f projection, Matrix4f view) {}
}
