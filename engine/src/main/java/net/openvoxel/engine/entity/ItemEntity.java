package net.openvoxel.engine.entity;

import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.item.ItemStack;

/**
 * A ground drop: a single ItemStack lying in the world waiting to be picked
 * up. Spawns with a small toss velocity, falls with the same gravity model
 * as falling blocks, then rests. Stackable drops merge when they touch;
 * players within pickup range absorb the stack into their inventory
 * (both driven by the server sim, which has world access — this class is
 * state + integration only, mirroring FallingBlockEntity's split).
 *
 * The wire carries spawn (pos + velocity + stack); clients integrate the
 * identical fall locally, so no per-tick move packets.
 */
public class ItemEntity extends Entity {
    /** Same gravity as falling blocks so drops land where they look like they should. */
    private static final double GRAVITY = 26.0;
    private static final double MAX_FALL_SPEED = 40.0;

    /** Ticks before the drop can be picked up (throws don't boomerang). */
    public static final int DEFAULT_PICKUP_DELAY = 10; // 0.5 s at 20 Hz
    /** Ticks until an unpicked drop despawns (MC's 5 minutes). */
    public static final int DESPAWN_AGE = 6000;

    private ItemStack stack;

    /** Ticks since spawn; the sim despawns at DESPAWN_AGE. */
    public int age;
    /** Ticks until pickup is allowed. */
    public int pickupDelay = DEFAULT_PICKUP_DELAY;
    /** True once resting on the ground (no more fall integration). */
    public boolean landed;

    public ItemEntity(ItemStack stack) {
        super(EntityType.ITEM, 0); // the stack field IS its storage
        if (stack == null) throw new IllegalArgumentException("drop needs a stack");
        this.stack = stack;
    }

    public ItemStack stack()              { return stack; }
    public void setStack(ItemStack stack) { this.stack = stack; }

    /**
     * Merges another drop's stack into this one if stackable. Returns the
     * leftover count that didn't fit (0 = the other entity should despawn).
     */
    public int tryMerge(ItemEntity other) {
        if (!stack.isStackableWith(other.stack)) return other.stack.count();
        int move = Math.min(other.stack.count(), stack.maxStack() - stack.count());
        stack.setCount(stack.count() + move);
        return other.stack.count() - move;
    }

    /** Server-side fall integration; landing detection lives in the sim
     *  (world access), same split as FallingBlockEntity. */
    @Override
    public void tick() {
        age++;
        if (pickupDelay > 0) pickupDelay--;
        if (landed) return;
        final double dt = 1.0 / VoxelEngine.WORLD_TICK_RATE;
        velocity.y -= GRAVITY * dt;
        if (velocity.y < -MAX_FALL_SPEED) velocity.y = -MAX_FALL_SPEED;
        position.x += velocity.x * dt;
        position.y += velocity.y * dt;
        position.z += velocity.z * dt;
    }
}
