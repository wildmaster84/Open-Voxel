package net.openvoxel.engine.item;

import net.openvoxel.engine.nbt.NbtCompound;
import net.openvoxel.engine.nbt.NbtList;

import java.util.Set;

/**
 * A fixed-size stack container. Every entity has one (size 0 is legal for
 * entities that carry nothing); storage block entities size by type; player
 * inventory size follows the UI that displays it (slot count comes from the
 * builder project).
 *
 * Empty slots are null. Optional container filtering (see
 * ItemStack.fitsContainer): acceptedTags limits what goes in at all
 * (bookshelf takes "book"), containerTag names this container for stacks
 * carrying their own canPlaceIn restriction (potion-only bag).
 *
 * Authority note: the server mutates through set()/add() (filter enforced);
 * clients apply sync deltas through setSilently() (server already decided).
 */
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

    /** Filter check only — can this stack go here at all? */
    public boolean canAccept(ItemStack stack) {
        return stack == null || stack.fitsContainer(acceptedTags, containerTag);
    }

    /** Filter-enforcing set; false when the stack is not allowed here. */
    public boolean set(int slot, ItemStack stack) {
        if (!canAccept(stack)) return false;
        slots[slot] = stack;
        markDirty();
        return true;
    }

    /** Sync path: apply whatever the server said, no filter. */
    public void setSilently(int slot, ItemStack stack) {
        slots[slot] = stack;
        markDirty();
    }

    /**
     * Merges into existing stackable slots first, then the first empty slot.
     * Returns the leftover count that did not fit (0 = all stored).
     */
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

    // ---- change notification ----

    /** Single listener (UI refresh, server sync trigger); null clears. */
    public void setDirtyListener(Runnable listener) { dirtyListener = listener; }
    private void markDirty() { if (dirtyListener != null) dirtyListener.run(); }

    // ---- persistence / wire ----

    /** Sparse encoding: only non-empty slots are written. */
    public NbtCompound toNbt() {
        NbtList list = new NbtList();
        for (int i = 0; i < slots.length; i++) {
            if (slots[i] == null) continue;
            list.add(new NbtCompound().putInt("slot", i).putCompound("stack", slots[i].toNbt()));
        }
        return new NbtCompound().putInt("size", slots.length).putList("slots", list);
    }

    /** Replaces contents from NBT written by toNbt(). Size must match. */
    public void fromNbt(NbtCompound nbt) {
        if (nbt == null) return;
        int stored = nbt.getInt("size", slots.length);
        if (stored != slots.length) {
            // The UI shapes the inventory size, so a redesign resizes saves.
            // Grow: old contents keep their slots, new cells start empty.
            // Shrink: out-of-range slots are dropped (logged, not silent).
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
