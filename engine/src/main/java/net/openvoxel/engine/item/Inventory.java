package net.openvoxel.engine.item;

import net.openvoxel.engine.nbt.NbtCompound;
import net.openvoxel.engine.nbt.NbtList;

import java.util.Set;

public final class Inventory {
    private final ItemStack[] slots;
    private final Set<String> acceptedTags;
    private final String containerTag;
    private Runnable dirtyListener;

    public Inventory(int size) { this(size, null, null); }

    public Inventory(int size, Set<String> acceptedTags, String containerTag) {
        if (size < 0) throw new IllegalArgumentException("negative inventory size");
        this.slots = new ItemStack[size];
        this.acceptedTags = acceptedTags != null ? acceptedTags : Set.of();
        this.containerTag = containerTag;
    }

    public int size()                { return slots.length; }
    public ItemStack get(int slot)   { return slots[slot]; }
    public Set<String> acceptedTags(){ return acceptedTags; }
    public String containerTag()     { return containerTag; }

    public boolean canAccept(ItemStack stack) {
        return stack == null || stack.fitsContainer(acceptedTags, containerTag);
    }

    public boolean set(int slot, ItemStack stack) {
        if (!canAccept(stack)) return false;
        slots[slot] = stack;
        markDirty();
        return true;
    }

    public void setSilently(int slot, ItemStack stack) {
        slots[slot] = stack;
        markDirty();
    }

    public int add(ItemStack stack) {
        if (stack == null || !canAccept(stack)) return stack != null ? stack.count() : 0;
        int left = stack.count();
        for (int i = 0; i < slots.length && left > 0; i++) {
            ItemStack s = slots[i];
            if (s == null || !s.isStackableWith(stack) || s.count() >= s.maxStack()) continue;
            int move = Math.min(left, s.maxStack() - s.count());
            s.setCount(s.count() + move);
            left -= move;
            markDirty();
        }
        for (int i = 0; i < slots.length && left > 0; i++) {
            if (slots[i] != null) continue;
            int move = Math.min(left, stack.maxStack());
            ItemStack placed = stack.copy();
            placed.setCount(move);
            slots[i] = placed;
            left -= move;
            markDirty();
        }
        return left;
    }

    public int firstEmpty() {
        for (int i = 0; i < slots.length; i++) if (slots[i] == null) return i;
        return -1;
    }

    public boolean isEmpty() {
        for (ItemStack s : slots) if (s != null) return false;
        return true;
    }

    public void clear() {
        for (int i = 0; i < slots.length; i++) slots[i] = null;
        markDirty();
    }


    public void setDirtyListener(Runnable listener) { dirtyListener = listener; }
    private void markDirty() { if (dirtyListener != null) dirtyListener.run(); }

    public NbtCompound toNbt() {
        NbtList list = new NbtList();
        for (int i = 0; i < slots.length; i++) {
            if (slots[i] == null) continue;
            list.add(new NbtCompound().putInt("slot", i).putCompound("stack", slots[i].toNbt()));
        }
        return new NbtCompound().putInt("size", slots.length).putList("slots", list);
    }

    public void fromNbt(NbtCompound nbt) {
        if (nbt == null) return;
        int stored = nbt.getInt("size", slots.length);
        if (stored != slots.length) {

            System.out.println("[inventory] size changed " + stored + " -> " + slots.length
                    + (stored > slots.length ? "; overflow slots dropped" : "; new slots empty"));
        }
        for (int i = 0; i < slots.length; i++) slots[i] = null;
        NbtList list = nbt.getList("slots");
        if (list != null) for (int i = 0; i < list.size(); i++) {
            NbtCompound e = list.getCompound(i);
            if (e == null) continue;
            int slot = e.getInt("slot", -1);
            if (slot >= 0 && slot < slots.length) slots[slot] = ItemStack.fromNbt(e.getCompound("stack"));
        }
        markDirty();
    }
}
