package net.openvoxel.engine.entity;

import org.joml.Vector3d;
import net.openvoxel.engine.item.Inventory;
import net.openvoxel.engine.world.World;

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

    /** True once the entity has come to rest (on the ground or on liquid).
     *  No further integration happens until something clears it - a re-toss,
     *  a push, a pickup. */
    public boolean landed;
    /** Last liquid state from {@link #integrate} - {@link #FLOAT_NONE},
     *  {@link #FLOAT_RISING} or {@link #FLOAT_RESTING}. Resting in water is
     *  deliberately NOT {@link #landed}: the entity is held up by the liquid,
     *  not sitting on anything, so it is free to move again the moment the
     *  water goes away or something pushes it. */
    public int floatState = FLOAT_NONE;

    /** Per-type gravity (blocks/s^2). */
    public double gravity() { return 26.0; }

    /** Per-type terminal fall speed (blocks/s). */
    public double maxFallSpeed() { return 40.0; }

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

    // ---- water floating ----
    /** When true this entity rides the surface of any liquid it lands in
     *  instead of sinking, so a mob floats without a swimming implementation.
     *  ON by default: a new entity type floats unless it opts out (falling
     *  blocks sink). The step itself needs the world, so it runs in the
     *  world's entity tick ({@link net.openvoxel.engine.world.World#tickEntities()}) - this class stays
     *  headless, same rule as the falling-block landing check. */
    public boolean floatOnWater = true;

    /** How far ABOVE the liquid surface the feet sit. 0 = exactly on the
     *  surface; negative sinks it (a dropped item half-submerged). */
    public double floatHeight = 0.0;

    /** Upward acceleration per block of submerged depth (1/s^2). This is the
     *  restoring force, and it is the whole reason a fast entity goes UNDER
     *  the surface: the deeper it gets the harder it is pushed back, so its
     *  speed is spent sinking rather than being cancelled at the surface line.
     *  A stiff spring instead would just stop it dead on contact - and at a
     *  0.05 s step anything above ~40 is too stiff to resolve, which rings
     *  forever instead of settling. */
    public static final double BUOYANCY_ACCEL = 25.0;
    /** Extra downward acceleration (blocks/s^2) while an entity is ABOVE the
     *  float height. Once it has bobbed clear of the surface the liquid no
     *  longer holds it up, so gravity reasserts and it comes back down
     *  quicker than it rose - which is what makes a bob read as a bob rather
     *  than a slow symmetric float.
     *
     *  <p>Deliberately a CONSTANT force, not a stiffer spring: the spring
     *  constant is what rings at a 0.05 s step (see {@link #BUOYANCY_ACCEL}),
     *  a constant cannot.
     *
     *  <p>Tuned by tracing a thrown drop's per-tick Y (rise/fall in ticks,
     *  then ticks to settle): 0 -> 15/15, 50; 6 -> 13/11, 41; 12 -> 12/10, 60;
     *  20 -> 12/8, never settles. 6 is the only value that shortens the
     *  descent AND settles faster than no boost at all - past it the extra
     *  arrival speed drives the overshoot below the surface and the bob rings
     *  instead of converging. */
    public static final double BUOYANCY_FALL_ACCEL = 6.0;
    /** How far ABOVE the surface the liquid still holds an entity (blocks).
     *  Inside this band the spring pulls it back down to the float height;
     *  past it the entity is clear of the water and falls normally. */
    public static final double BUOYANCY_RANGE = 0.5;
    /** Within this distance of the float height the bob is over and the entity
     *  counts as resting. */
    public static final double BUOYANCY_SETTLE_DISTANCE = 0.05;
    /** Speed (blocks/s) below which a floating entity counts as stopped. */
    public static final double BUOYANCY_SETTLE_SPEED = 0.05;
    /** Fraction of velocity kept per second while in liquid. Water grips in
     *  every direction, so this both arrests a plunge and makes a floating
     *  entity glide to a stop instead of sliding across the surface at
     *  whatever speed it arrived with. */
    public static final double LIQUID_DRAG = 0.02;

    /** No liquid in the entity's column this step. */
    public static final int FLOAT_NONE = 0;
    /** In liquid, still moving. */
    public static final int FLOAT_RISING = 1;
    /** In liquid and bobbed to a stop on the surface. */
    public static final int FLOAT_RESTING = 2;

    /** One buoyancy step, called by whoever integrates this entity (the world
     *  tick, the server's drop pass, the client's drop renderer) after its own
     *  gravity, with the liquid surface Y (the top of the surface cell).
     *
     *  <p>Nothing is snapped. While the feet are below the surface the entity
     *  is pushed up in proportion to how deep it is and its vertical motion is
     *  damped, so it rises, overshoots a little, and bobs to a stop on the
     *  surface. Above the surface it is untouched, leaving falling to gravity.
     *
     *  <p>Returns {@link #FLOAT_RESTING} once it has bobbed to a stop at its
     *  rest height, {@link #FLOAT_RISING} while it is still moving. */
    public int applyBuoyancy(double surfaceY, double dt) {
        final double floatY = surfaceY + floatHeight;
        final double submerged = floatY - position.y;   // >0 = below the surface
        if (submerged < -BUOYANCY_RANGE) return FLOAT_NONE;  // clear of the water

        // Restoring force grows with depth, so an entity arriving with speed
        // spends it going under and is then pushed back up. It is the only
        // vertical force while the entity is in the water - the liquid holds it
        // up - so the balance point is exactly the float height.
        velocity.y += BUOYANCY_ACCEL * submerged * dt;

        // Above the float height it has bobbed clear of the surface, so the
        // liquid stops holding it up and gravity reasserts: the descent is
        // quicker than the buoyancy-driven rise.
        if (submerged < 0) velocity.y -= BUOYANCY_FALL_ACCEL * dt;

        // Water grips in every direction, not just sideways. This is what
        // removes the bob's energy so it converges instead of ringing.
        final double keep = Math.pow(LIQUID_DRAG, dt);
        velocity.mul(keep);

        if (Math.abs(submerged) < BUOYANCY_SETTLE_DISTANCE
                && velocity.length() < BUOYANCY_SETTLE_SPEED) {
            // Settle onto the exact float height. The last step of the bob is
            // sub-centimetre, so this is the bob ending, not a teleport - and
            // without it the entity stops wherever the final step happened to
            // leave it.
            position.y = floatY;
            velocity.set(0, 0, 0);
            return FLOAT_RESTING;
        }
        return FLOAT_RISING;
    }

    /** One integration step: gravity, then the liquid response when this
     *  entity floats, then the move, then the solid landing check.
     *
     *  <p>This is the ONE place entity motion happens. Every simulation that
     *  moves an entity calls this instead of rolling its own gravity + move,
     *  so {@link #floatOnWater} works for any entity type by setting the flag
     *  - no per-type integration code, no per-type landing rule. */
    public void integrate(World world, double dt) {
        if (landed) return;

        // Liquid first, on the true velocity: the damping has to see the speed
        // the entity actually has, not one already contaminated by this step's
        // gravity, or the spring settles at the wrong height.
        int state = FLOAT_NONE;
        if (floatOnWater && world != null) state = world.applyBuoyancy(this, dt);
        floatState = state;

        // Resting in water is not landing - the liquid is holding the entity
        // up, not the ground - so it stays free to move again.
        if (state == FLOAT_RESTING) return;

        // Gravity only when the liquid is not holding the entity up: in the
        // water the buoyancy spring is the whole vertical force, which is what
        // makes the float height independent of gravity.
        if (state == FLOAT_NONE) {
            velocity.y -= gravity() * dt;
            if (velocity.y < -maxFallSpeed()) velocity.y = -maxFallSpeed();
        }

        position.x += velocity.x * dt;
        position.y += velocity.y * dt;
        position.z += velocity.z * dt;

        if (state == FLOAT_NONE && world != null
                && velocity.y <= 0 && world.isSolidBelow(this)) {
            position.y = Math.floor(position.y - 1e-3) + 1;
            velocity.set(0, 0, 0);
            landed = true;
        }
    }

    /** Called once per world tick (currently only the client render thread
     *  ticks entities; the dedicated server does not). Behaviour only -
     *  motion lives in {@link #integrate}. */
    public abstract void tick();
}
