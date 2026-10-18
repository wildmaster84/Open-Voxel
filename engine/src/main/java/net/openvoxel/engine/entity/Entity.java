package net.openvoxel.engine.entity;

import org.joml.Vector3d;
import net.openvoxel.engine.item.Inventory;

/**
 * Base of every thing in the world that isn't a block: players, mobs,
 * dropped items. Position + yaw/pitch + velocity + a per-entity tick.
 * Subclasses implement behavior; rendering is a separate concern so the
 * dedicated server can tick entities headlessly.
 *
 * Positions are f64: f32 quantized past ~16.7M blocks (the far-world camera
 * shake). Velocity is blocks/sec; the server sim integrates it (with
 * per-type gravity/drag) and clients dead-reckon the same trajectory.
 */
public abstract class Entity {

    public final EntityType type;
    /** Server-assigned; 0 until the server introduces the entity. */
    public int entityId;

    /** Every entity carries an inventory — storage size is chosen by the
     *  subclass (0 for entities that hold nothing, e.g. falling blocks;
     *  player inventory size follows the UI that displays it). Server owns
     *  the contents; clients see sync deltas. */
    private final Inventory inventory;

    // Position = feet-center (matches block collision coordinates).
    public final Vector3d position = new Vector3d();
    public float yaw, pitch;

    /** Velocity in blocks/sec. Plugins set this directly (thrown entities)
     *  or via {@link #setVelocity}; the server broadcasts changes with
     *  ENTITY_VELOCITY so clients integrate the identical path. */
    public final Vector3d velocity = new Vector3d();

    // ---- health ----
    public float health = 20f;
    public float maxHealth = 20f;
    /** Set when health hits 0; cleared on respawn. */
    public boolean dead;

    protected Entity(EntityType type, int inventorySize) {
        this.type = type;
        this.inventory = new Inventory(inventorySize);
    }

    public Inventory inventory() { return inventory; }

    // ---- riding ----
    // The entity this one is riding (its vehicle), and the entities riding
    // this one (its passengers). Links are always kept symmetric: setting
    // one side sets the other. Server owns the relationships; clients get
    // them via ENTITY_RIDE for rendering/local prediction.
    private volatile Entity vehicle;
    private final java.util.List<Entity> passengers =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    /** The entity this one is riding, or null. */
    public Entity getVehicle() { return vehicle; }

    /** Live view of this entity's passengers (may be empty). */
    public java.util.List<Entity> getPassengers() { return passengers; }

    public boolean isPassenger() { return vehicle != null; }
    public boolean isVehicle()   { return !passengers.isEmpty(); }

    // ---- sitting ----
    // Seated with NO vehicle (the ground, a chair...). Distinct from riding:
    // riding implies the passenger pose, sitting uses its own pose and
    // animation. Runtime-only state — owned by the server, mirrored on the
    // client via ENTITY_RIDE(-1).
    private volatile boolean sitting;

    public boolean isSitting() { return sitting; }
    public void setSitting(boolean sitting) { this.sitting = sitting; }

    /** Y offset from this entity's feet to a passenger's seat (feet).
     *  Per-type: a player carries riders on the shoulders (~1.6), a flat
     *  block entity seats at its top face (~1.0). */
    public double rideOffsetY() { return 1.0; }

    /** Seat position for passenger #index (multi-seat vehicles would space
     *  them; single-seat entities ignore the index). Writes into out. */
    public void seatPosition(int index, Vector3d out) {
        out.set(position.x, position.y + rideOffsetY(), position.z);
    }

    /** Mounts a vehicle. Returns false when the link is impossible
     *  (self, null, or a cycle: your vehicle may not be your own
     *  passenger). Symmetric: the vehicle gains this entity as a passenger.
     *  Events/cancellation live a level up (game server), not here. */
    public boolean startRiding(Entity newVehicle) {
        if (newVehicle == null || newVehicle == this) return false;
        for (Entity v = newVehicle; v != null; v = v.getVehicle())
            if (v == this) return false; // would create a riding cycle
        if (vehicle == newVehicle) return true; // already riding it
        stopRiding();
        vehicle = newVehicle;
        if (!newVehicle.passengers.contains(this))
            newVehicle.passengers.add(this);
        return true;
    }

    /** Dismounts. Symmetric: the vehicle loses this entity as a passenger. */
    public void stopRiding() {
        Entity v = vehicle;
        if (v == null) return;
        vehicle = null;
        v.passengers.remove(this);
    }

    /** Sets velocity (blocks/sec). Server-side, also pushes an
     *  ENTITY_VELOCITY update to all clients watching the entity. */
    public void setVelocity(double vx, double vy, double vz) {
        velocity.set(vx, vy, vz);
        java.util.function.Consumer<Entity> sink = velocitySink;
        if (sink != null) sink.accept(this);
    }

    public Vector3d getVelocity() { return velocity; }

    /** Convenience for "thrown" motion: aim + speed. Takes the SAME yaw/pitch
     *  convention the wire carries (Player.getLocation()), so
     *  {@code launch(speed, loc.getYaw(), loc.getPitch())} throws where the
     *  player is looking. Sign pattern (-sin, -sinP, -cos) is PROVEN by
     *  logged throw data (2026-10-08): velocity comes out equal to
     *  speed·(raycast view dir) — verified against InputHandler's
     *  (sinY·cosP, -sinP, -cosY·cosP) with wireYaw = -cameraYaw. */
    public void launch(double speed, double yawDeg, double pitchDeg) {
        double yaw = Math.toRadians(yawDeg), pitch = Math.toRadians(pitchDeg);
        double cosP = Math.cos(pitch);
        setVelocity(-speed * Math.sin(yaw) * cosP,
                    -speed * Math.sin(pitch),
                    -speed * Math.cos(yaw) * cosP);
    }

    /** Server hook: notified after setVelocity so the change hits the wire.
     *  Wired by the game server; null on the client. */
    public volatile java.util.function.Consumer<Entity> velocitySink;

    /** Called once per world tick (currently only the client render thread
     *  ticks entities; the dedicated server does not). */
    public abstract void tick();
}
