package net.openvoxel.engine.world.blockentity;

import net.openvoxel.engine.nbt.NbtCompound;

/**
 * A block with custom data attached — the base for storage containers and
 * anything else that is "a block that knows things". Lives in its chunk,
 * persists with it, and marks the chunk dirty when its contents change
 * (wired via the dirty callback the chunk installs on registration).
 *
 * The type id comes from BlockEntityType's registry; arbitrary extra state
 * goes in data() (NBT). Subclasses override save()/load() to add their
 * own fields on top of the base type+data encoding.
 */
public class BlockEntity {
    private final int typeId;
    public final int x, y, z; // world block position

    private final NbtCompound data = new NbtCompound();
    private Runnable dirtyCallback;

    public BlockEntity(int typeId, int x, int y, int z) {
        this.typeId = typeId;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public int typeId()        { return typeId; }
    /** Mutable custom data — call markDirty() after mutating. */
    public NbtCompound data()  { return data; }

    /** Installed by the chunk when the entity is registered. */
    public void setDirtyCallback(Runnable callback) { dirtyCallback = callback; }
    protected void markDirty() { if (dirtyCallback != null) dirtyCallback.run(); }

    public NbtCompound save() {
        return new NbtCompound()
                .putInt("type", typeId)
                .putCompound("data", data.copy());
    }

    public void load(NbtCompound nbt) {
        NbtCompound d = nbt != null ? nbt.getCompound("data") : null;
        if (d != null) data.putAll(d);
    }
}
