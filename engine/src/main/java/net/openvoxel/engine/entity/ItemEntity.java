package net.openvoxel.engine.entity;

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
    /** Ticks before the drop can be picked up (throws don't boomerang). */
    public static final int DEFAULT_PICKUP_DELAY = 10; // 0.5 s at 20 Hz
    /** Ticks before a PLAYER-THROWN drop can be picked up. MC uses 40 here
     *  and 10 for every other source (wiki, Item (entity): "a delay of 10
     *  ticks (half a second) ... or 40 ticks (2 seconds) if thrown by a
     *  player"). At the default 10 the ~0.4 s toss flight eats the whole
     *  window, so the item is re-absorbed the tick it lands and you never
     *  see it hit the ground. */
    public static final int PLAYER_DROP_PICKUP_DELAY = 40; // 2 s at 20 Hz
    /** Ticks until an unpicked drop despawns (MC's 5 minutes). */
    public static final int DESPAWN_AGE = 6000;

    private ItemStack stack;

    /** Ticks since spawn; the sim despawns at DESPAWN_AGE. */
    public int age;
    /** Ticks until pickup is allowed. */
    public int pickupDelay = DEFAULT_PICKUP_DELAY;

    public ItemEntity(ItemStack stack) {
        super(EntityType.ITEM, 0); // the stack field IS its storage
        if (stack == null) throw new IllegalArgumentException("drop needs a stack");
        this.stack = stack;
        this.floatOnWater = true;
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

    /** Lifetime only. Motion is {@link Entity#integrate} - shared with every
     *  other entity so floatOnWater needs no drop-specific code. */
    @Override
    public void tick() {
        age++;
        if (pickupDelay > 0) pickupDelay--;
    }
}
