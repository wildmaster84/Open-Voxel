package net.openvoxel.engine.world.blockentity;

import net.openvoxel.engine.item.Inventory;
import net.openvoxel.engine.nbt.NbtCompound;

import java.util.Set;

public class ContainerBlockEntity extends BlockEntity {
    private final Inventory inventory;
    private String customName;

    public ContainerBlockEntity(int typeId, int x, int y, int z,
                                int size, Set<String> acceptedTags, String containerTag) {
        super(typeId, x, y, z);
        this.inventory = new Inventory(size, acceptedTags, containerTag);
        this.inventory.setDirtyListener(this::markDirty);
    }

    public Inventory inventory() { return inventory; }

    public String customName()              { return customName; }
    public void setCustomName(String name)  { customName = name; markDirty(); }

    @Override
    public NbtCompound save() {
        NbtCompound n = super.save();
        n.putCompound("inv", inventory.toNbt());
        if (customName != null) n.putString("customName", customName);
        return n;
    }

    @Override
    public void load(NbtCompound nbt) {
        super.load(nbt);
        if (nbt == null) return;
        inventory.fromNbt(nbt.getCompound("inv"));
        customName = nbt.getString("customName");
    }
}