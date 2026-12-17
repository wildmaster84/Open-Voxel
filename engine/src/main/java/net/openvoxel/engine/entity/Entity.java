package net.openvoxel.engine.entity;

import org.joml.Vector3d;
import net.openvoxel.engine.item.Inventory;
import net.openvoxel.engine.world.World;

public abstract class Entity {

    public final EntityType type;
    public int entityId;
    private final Inventory inventory;
    public final Vector3d position = new Vector3d();
    public float yaw, pitch;
    public final Vector3d velocity = new Vector3d();
    public boolean landed;
    public int floatState = FLOAT_NONE;
    public double gravity() { return 26.0; }
    public double maxFallSpeed() { return 40.0; }
    public float health = 20f;
    public float maxHealth = 20f;
    public boolean dead;

    protected Entity(EntityType type, int inventorySize) {
        this.type = type;
        this.inventory = new Inventory(inventorySize);
    }

    public Inventory inventory() { return inventory; }
	
    private volatile Entity vehicle;
    private final java.util.List<Entity> passengers =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    public Entity getVehicle() { return vehicle; }

    public java.util.List<Entity> getPassengers() { return passengers; }

    public boolean isPassenger() { return vehicle != null; }
    public boolean isVehicle()   { return !passengers.isEmpty(); }

    private volatile boolean sitting;

    public boolean isSitting() { return sitting; }
    public void setSitting(boolean sitting) { this.sitting = sitting; }

    public double rideOffsetY() { return 1.0; }

    public void seatPosition(int index, Vector3d out) {
        out.set(position.x, position.y + rideOffsetY(), position.z);
    }

    public boolean startRiding(Entity newVehicle) {
        if (newVehicle == null || newVehicle == this) return false;
        for (Entity v = newVehicle; v != null; v = v.getVehicle())
            if (v == this) return false;
        if (vehicle == newVehicle) return true;
        stopRiding();
        vehicle = newVehicle;
        if (!newVehicle.passengers.contains(this))
            newVehicle.passengers.add(this);
        return true;
    }

    public void stopRiding() {
        Entity v = vehicle;
        if (v == null) return;
        vehicle = null;
        v.passengers.remove(this);
    }

    public void setVelocity(double vx, double vy, double vz) {
        velocity.set(vx, vy, vz);
        java.util.function.Consumer<Entity> sink = velocitySink;
        if (sink != null) sink.accept(this);
    }

    public Vector3d getVelocity() { return velocity; }

    public void launch(double speed, double yawDeg, double pitchDeg) {
        double yaw = Math.toRadians(yawDeg), pitch = Math.toRadians(pitchDeg);
        double cosP = Math.cos(pitch);
        setVelocity(-speed * Math.sin(yaw) * cosP,
                    -speed * Math.sin(pitch),
                    -speed * Math.cos(yaw) * cosP);
    }

    public volatile java.util.function.Consumer<Entity> velocitySink;

    public boolean floatOnWater = true;

    public double floatHeight = 0.0;

    public static final double BUOYANCY_ACCEL = 25.0;
    public static final double BUOYANCY_FALL_ACCEL = 6.0;
    public static final double BUOYANCY_RANGE = 0.5;
    public static final double BUOYANCY_SETTLE_DISTANCE = 0.05;
    public static final double BUOYANCY_SETTLE_SPEED = 0.05;
    public static final double LIQUID_DRAG = 0.02;
    public static final int FLOAT_NONE = 0;
    public static final int FLOAT_RISING = 1;
    public static final int FLOAT_RESTING = 2;

    public int applyBuoyancy(double surfaceY, double dt) {
        final double floatY = surfaceY + floatHeight;
        final double submerged = floatY - position.y;
        if (submerged < -BUOYANCY_RANGE) return FLOAT_NONE;

        velocity.y += BUOYANCY_ACCEL * submerged * dt;

        if (submerged < 0) velocity.y -= BUOYANCY_FALL_ACCEL * dt;

        final double keep = Math.pow(LIQUID_DRAG, dt);
        velocity.mul(keep);

        if (Math.abs(submerged) < BUOYANCY_SETTLE_DISTANCE
                && velocity.length() < BUOYANCY_SETTLE_SPEED) {
            position.y = floatY;
            velocity.set(0, 0, 0);
            return FLOAT_RESTING;
        }
        return FLOAT_RISING;
    }

    public void integrate(World world, double dt) {
        if (landed) return;

        int state = FLOAT_NONE;
        if (floatOnWater && world != null) state = world.applyBuoyancy(this, dt);
        floatState = state;

        if (state == FLOAT_RESTING) return;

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

    public abstract void tick();
}
