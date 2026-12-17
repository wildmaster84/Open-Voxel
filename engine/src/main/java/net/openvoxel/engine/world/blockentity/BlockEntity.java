package net.openvoxel.engine.world.blockentity;

import net.openvoxel.engine.nbt.NbtCompound;

public class BlockEntity {
    private final int typeId;
    public final int x, y, z;

    private final NbtCompound data = new NbtCompound();
    private Runnable dirtyCallback;

    public BlockEntity(int typeId, int x, int y, int z) {
        this.typeId = typeId;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public int typeId()        { return typeId; }
    public NbtCompound data()  { return data; }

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
