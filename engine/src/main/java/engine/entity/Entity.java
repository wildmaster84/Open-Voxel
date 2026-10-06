package engine.entity;

import org.joml.Vector3f;

/**
 * Base of every thing in the world that isn't a block: players, mobs,
 * dropped items. Position + yaw/pitch + velocity + a per-entity tick.
 * Subclasses implement behavior; rendering is a separate concern so the
 * dedicated server can tick entities headlessly.
 */
public abstract class Entity {

    public final EntityType type;
    /** Server-assigned; 0 until the server introduces the entity. */
    public int entityId;

    // Position = feet-center (matches block collision coordinates).
    public final Vector3f position = new Vector3f();
    public float yaw, pitch;

    // ---- health ----
    public float health = 20f;
    public float maxHealth = 20f;
    /** Set when health hits 0; cleared on respawn. */
    public boolean dead;

    protected Entity(EntityType type) {
        this.type = type;
    }

    /** Called once per world tick (currently only the client render thread
     *  ticks entities; the dedicated server does not). */
    public abstract void tick();
}
