package net.openvoxel.engine.entity;

import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.nbt.NbtCompound;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.model.BlockModel;
import net.openvoxel.engine.physics.AABB;
import net.openvoxel.engine.world.block.Block;

public class FallingBlockEntity extends Entity {
    public final long blockState;
    private static final double GRAVITY = 26.0; // blocks/s^2
    private static final double MAX_FALL_SPEED = 40.0;

    public FallingBlockEntity(long blockState) {
        super(EntityType.FALLING_BLOCK, 0);
        this.blockState = blockState;
        this.floatOnWater = false;
        Block type = BlockRegistry.byId(BlockState.typeId(blockState));
        BlockModel model = type.model(blockState);
        if (model != null) {
            AABB b = model.bounds;
            this.width  = Math.max(0.05, b.maxX - b.minX);
            this.depth  = Math.max(0.05, b.maxZ - b.minZ);
            this.height = Math.max(0.05, b.maxY - b.minY);
            this.hitboxOffsetY = -0.5 + b.minY;
            this.standHeight = this.height;
        } else {
            this.width = 1.0;
            this.depth = 1.0;
            this.height = 1.0;
            this.hitboxOffsetY = -0.5;
        }
    }

    public double predictedY(double elapsed) {
        double t = elapsed;
        double v = GRAVITY * t;
        if (v > MAX_FALL_SPEED) {
            double cappedT = MAX_FALL_SPEED / GRAVITY;
            return position.y
                    - 0.5 * GRAVITY * cappedT * cappedT
                    - MAX_FALL_SPEED * (t - cappedT);
        }
        return position.y - 0.5 * GRAVITY * t * t;
    }

    public static double fallTime(double distance) {
        double t = Math.sqrt(2.0 * distance / GRAVITY);
        double v = GRAVITY * t;
        if (v > MAX_FALL_SPEED) {
            double cappedDist = 0.5 * GRAVITY * (MAX_FALL_SPEED / GRAVITY) * (MAX_FALL_SPEED / GRAVITY);
            return MAX_FALL_SPEED / GRAVITY + (distance - cappedDist) / MAX_FALL_SPEED;
        }
        return t;
    }

    @Override
    public void tick() {
        if (landed) return;
        final double dt = 1.0 / VoxelEngine.WORLD_TICK_RATE; // integrate at the world tick rate
        velocity.y -= GRAVITY * dt;
        if (velocity.y < -MAX_FALL_SPEED) velocity.y = -MAX_FALL_SPEED;
        position.x += velocity.x * dt;
        position.y += velocity.y * dt;
        position.z += velocity.z * dt;
    }

    public static double getGravity() { return GRAVITY; }
    public static double getMaxFallSpeed() { return MAX_FALL_SPEED; }

    @Override
    protected void writeExtraNbt(NbtCompound n) {
        n.putLong("blockState", blockState);
    }

    public static FallingBlockEntity fromNbt(NbtCompound n) {
        return new FallingBlockEntity(n.getLong("blockState", 0));
    }


    @Override
    public void integrate(World world, double dt) { }
}
