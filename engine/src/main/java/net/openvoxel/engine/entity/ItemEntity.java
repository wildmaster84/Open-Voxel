package net.openvoxel.engine.entity;

import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.nbt.NbtCompound;

public class ItemEntity extends Entity {
    public static final int DEFAULT_PICKUP_DELAY = 10;
    public static final int PLAYER_DROP_PICKUP_DELAY = 40;
    public static final int DESPAWN_AGE = 6000;

    private ItemStack stack;
    public int age;
    public int pickupDelay = DEFAULT_PICKUP_DELAY;

    public ItemEntity(ItemStack stack) {
        super(EntityType.ITEM, 0);
        if (stack == null) throw new IllegalArgumentException("drop needs a stack");
        this.stack = stack;
        this.floatOnWater = true;
        this.width = 0.25;
        this.depth = 0.25;
        this.height = 0.25;
    }

    public ItemStack stack()              { return stack; }
    public void setStack(ItemStack stack) { this.stack = stack; }

    @Override
    protected void writeExtraNbt(NbtCompound n) {
        n.putCompound("item", stack.toNbt());
        n.putInt("age", age);
        n.putInt("pickupDelay", pickupDelay);
    }

    @Override
    protected void readExtraNbt(NbtCompound n) {
        age = n.getInt("age", age);
        pickupDelay = n.getInt("pickupDelay", pickupDelay);
    }

    public static ItemEntity fromNbt(NbtCompound n) {
        ItemStack s = ItemStack.fromNbt(n.getCompound("item"));
        return s == null ? null : new ItemEntity(s);
    }

    public int tryMerge(ItemEntity other) {
        if (!stack.isStackableWith(other.stack)) return other.stack.count();
        int move = Math.min(other.stack.count(), stack.maxStack() - stack.count());
        stack.setCount(stack.count() + move);
        return other.stack.count() - move;
    }

    @Override
    public void tick() {
        age++;
        if (pickupDelay > 0) pickupDelay--;
    }
}
