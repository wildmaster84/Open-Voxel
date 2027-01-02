package net.openvoxel.engine.entity;

import org.joml.Vector3d;
import net.openvoxel.engine.item.Inventory;
import net.openvoxel.engine.nbt.NbtCompound;
import net.openvoxel.engine.physics.AABB;
import net.openvoxel.engine.physics.Collision;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.LiquidProperties;
import net.openvoxel.engine.world.block.Block;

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

    public double width = 0.6;
    public double depth = 0.6;
    public double height = 1.8;
    public double hitboxOffsetY = 0.0;
    public double standHeight = 1.8;
    /** Uniform scale applied to the model-derived hitbox and the rendered model. 1.0 = natural size. */
    public double scale = 1.0;
    private double baseWidth = 0.6, baseDepth = 0.6, baseHeight = 1.8, baseOffsetY = 0.0;
    private boolean baseCaptured = false;
    public double stepHeight = 0.0;
    public boolean autoIntegrate = true;
    public boolean solid = false;
    public boolean swimUp;

    protected Entity(EntityType type, int inventorySize) {
        this.type = type;
        this.inventory = new Inventory(inventorySize);
    }

    public Inventory inventory() { return inventory; }

    // TODO: Remove in favor of model driven data
    public AABB bounds() {
        double th = Math.toRadians(yaw);
        double c = Math.abs(Math.cos(th)), s = Math.abs(Math.sin(th));
        double ex = (width * c + depth * s) * 0.5;
        double ez = (width * s + depth * c) * 0.5;
        return new AABB(position.x - ex, position.y + hitboxOffsetY, position.z - ez,
                position.x + ex, position.y + hitboxOffsetY + height, position.z + ez);
    }

    public void hitboxFromModel(net.openvoxel.engine.character.ModelData model) {
        if (model == null || model.vertices.length == 0) return;
        baseWidth  = Math.max(0.05, model.bodyMaxX - model.bodyMinX);
        baseDepth  = Math.max(0.05, model.bodyMaxZ - model.bodyMinZ);
        baseHeight = Math.max(0.05, model.bodyMaxY - model.bodyMinY);
        baseOffsetY = model.bodyMinY;
        baseCaptured = true;
        applyScale();
    }

    // Sizes the hitbox from the model's full bounds (legs, arms, capes, ect)
    public void hitboxFromModelBounds(net.openvoxel.engine.character.ModelData model) {
        if (model == null || model.vertices.length == 0) return;
        baseWidth  = Math.max(0.05, model.maxX - model.minX);
        baseDepth  = Math.max(0.05, model.maxZ - model.minZ);
        baseHeight = Math.max(0.05, model.maxY - model.minY);
        baseOffsetY = model.minY;
        baseCaptured = true;
        applyScale();
    }

    /** Sets the entity's uniform scale and re-derives its hitbox from the unscaled base. */
    public void setScale(double s) {
        if (!baseCaptured) {
            baseWidth = width; baseDepth = depth; baseHeight = height; baseOffsetY = hitboxOffsetY;
            baseCaptured = true;
        }
        scale = Math.max(0.05, s);
        applyScale();
    }

    private void applyScale() {
        width = baseWidth * scale;
        depth = baseDepth * scale;
        height = baseHeight * scale;
        standHeight = height;
        hitboxOffsetY = baseOffsetY * scale;
    }
	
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
    public static final double LIQUID_DRAG = 0.02;
    /** Swim-up speed cap per block of water left to the surface: the swimmer
     *  eases in to the surface so the float spring can catch it. */
    public static final double SURFACE_APPROACH = 2.0;
    public static final int FLOAT_NONE = 0;
    public static final int FLOAT_RISING = 1;
    public static final int FLOAT_RESTING = 2;

    public int applyBuoyancy(double surfaceY, double dt,
                             double flowX, double flowY, double flowZ) {
        final double floatY = surfaceY + floatHeight;
        final double submerged = floatY - position.y;
        if (submerged < -BUOYANCY_RANGE) return FLOAT_NONE;

        velocity.y += BUOYANCY_ACCEL * submerged * dt;

        if (submerged < 0) velocity.y -= BUOYANCY_FALL_ACCEL * dt;

        applyLiquidFlow(flowX, flowY, flowZ, dt);

        // Hovering at the surface. The spring keeps running, so the body
        // overshoots, dips back under and floats up again instead of
        // snapping dead to floatY.
        if (Math.abs(submerged) < BUOYANCY_SETTLE_DISTANCE) return FLOAT_RESTING;
        return FLOAT_RISING;
    }

    /** Liquid drag pulls the entity toward the liquid's own flow velocity:
     *  still liquid stops it, a current carries it. */
    public void applyLiquidFlow(double flowX, double flowY, double flowZ, double dt) {
        final double keep = Math.pow(LIQUID_DRAG, dt);
        final double pull = 1.0 - keep;
        velocity.x = velocity.x * keep + flowX * pull;
        velocity.y = velocity.y * keep + flowY * pull;
        velocity.z = velocity.z * keep + flowZ * pull;
    }

    public void integrate(World world, double dt) {
        landed = false;

        if (world != null) {
            Collision.depenetrate(world, position, width, depth, height, hitboxOffsetY, this);
        }

        int state = FLOAT_NONE;
        if (floatOnWater && world != null) state = world.applyBuoyancy(this, dt);
        floatState = state;

        if (state == FLOAT_NONE) {
            applyVerticalForce(world, dt);
        }

        double dy = velocity.y * dt;
        if (world != null) {
            AABB box = Collision.box(position.x, position.y + hitboxOffsetY, position.z,
                    width, depth, height);
            double resolvedDy = Collision.collideY(box,
                    Collision.nearbyColliders(world, box, 0, dy, 0, this), dy);
            if (resolvedDy != dy) {
                if (dy < 0) landed = true;
                velocity.y = 0;
                dy = resolvedDy;
            }
        }
        position.y += dy;
        moveHorizontal(world, velocity.x * dt, velocity.z * dt);

        if (landed) velocity.set(0, 0, 0);
    }

    /** Vertical force for one tick when the entity is not floating at a surface:
     *  gravity, or the liquid's sink/swim model when the feet are in liquid. */
    protected void applyVerticalForce(World world, double dt) {
        LiquidProperties liquid = world != null ? liquidAtFeet(world) : null;
        if (liquid != null) {
            double surfaceY = world.liquidSurfaceY(position.x, position.y, position.z);
            double submerged = Double.isNaN(surfaceY) ? Double.NaN : surfaceY - position.y;
            if (swimUp && !Double.isNaN(submerged) && submerged <= BUOYANCY_RANGE) {
                // Swimming up at the surface: float with the same spring the
                // buoyant entities use, so the body eases into the water and
                // settles there instead of being launched out of it.
                velocity.y += BUOYANCY_ACCEL * submerged * dt;
                if (submerged < 0) velocity.y -= BUOYANCY_FALL_ACCEL * dt;
                applyLiquidFlow(0, 0, 0, dt);
                return;
            }
            velocity.y += (swimUp ? liquid.swimUpAccel : liquid.gravity) * dt;
            if (swimUp && !Double.isNaN(submerged)) {
                double cap = Math.max(0.0, submerged) * SURFACE_APPROACH;
                if (velocity.y > cap) velocity.y = cap;
            }
            if (velocity.y > liquid.vyUpMax) velocity.y = liquid.vyUpMax;
            if (velocity.y < liquid.vyDownMax) velocity.y = liquid.vyDownMax;
            return;
        }
        velocity.y -= gravity() * dt;
        if (velocity.y < -maxFallSpeed()) velocity.y = -maxFallSpeed();
    }

    /** Liquid the entity's feet are standing in, or null. */
    protected LiquidProperties liquidAtFeet(World world) {
        int x = (int) Math.floor(position.x);
        int y = (int) Math.floor(position.y);
        int z = (int) Math.floor(position.z);
        if (y < 0 || y >= Chunk.HEIGHT) return null;
        Block type = BlockRegistry.byId(BlockState.typeId(world.getState(x, y, z)));
        return type.isLiquid() ? LiquidProperties.of(type.getId()) : null;
    }

    /** True when this entity may climb a step while walking. */
    protected boolean canStepUp() {
        return landed && velocity.y <= 1e-4;
    }

    /** Moves horizontally with the entity's hitbox, stopping at solid BlockRegistry. */
    private void moveHorizontal(World world, double dx, double dz) {
        if (dx == 0 && dz == 0) return;
        if (world == null) {
            position.x += dx;
            position.z += dz;
            return;
        }
        int blocked = Collision.moveHorizontal(world, position, width, depth, height,
                hitboxOffsetY, stepHeight, dx, dz, canStepUp(), this);
        if ((blocked & Collision.BLOCKED_X) != 0) velocity.x = 0;
        if ((blocked & Collision.BLOCKED_Z) != 0) velocity.z = 0;
    }

    public abstract void tick();

    public NbtCompound toNbt() {
        NbtCompound n = new NbtCompound();
        n.putInt("type", type.id);
        n.putInt("id", entityId);
        n.putVector3d("pos", position);
        n.putVector3d("vel", velocity);
        n.putFloat("yaw", yaw);
        n.putFloat("pitch", pitch);
        n.putFloat("health", health);
        n.putFloat("maxHealth", maxHealth);
        n.putBoolean("dead", dead);
        n.putBoolean("landed", landed);
        writeExtraNbt(n);
        return n;
    }

    protected void writeExtraNbt(NbtCompound n) {}

    public void readNbt(NbtCompound n) {
        if (n == null) return;
        entityId = n.getInt("id", entityId);
        Vector3d p = n.getVector3d("pos", null);
        if (p != null) position.set(p);
        Vector3d v = n.getVector3d("vel", null);
        if (v != null) velocity.set(v);
        yaw = n.getFloat("yaw", yaw);
        pitch = n.getFloat("pitch", pitch);
        health = n.getFloat("health", health);
        maxHealth = n.getFloat("maxHealth", maxHealth);
        dead = n.getBoolean("dead", dead);
        landed = n.getBoolean("landed", landed);
        readExtraNbt(n);
    }

    protected void readExtraNbt(NbtCompound n) {}

    public static Entity fromNbt(NbtCompound n) {
        if (n == null) return null;
        EntityType t = EntityType.fromId(n.getInt("type", -1));
        if (t == null) return null;
        Entity e = t.create(n);
        if (e == null) return null;
        e.readNbt(n);
        return e;
    }
}
