package net.openvoxel.engine.world.blockentity;

import net.openvoxel.engine.item.Inventory;
import net.openvoxel.engine.nbt.NbtCompound;

import java.util.Set;

/**
 * A storage container block entity: an Inventory plus an optional custom
 * name (the label its UI shows). The inventory's accepted-tags/container-tag
 * filter is what makes "a bookshelf that only takes books" or "a bag that
 * only takes potions" — see Inventory and ItemStack.fitsContainer.
 *
 * Contents changes propagate: inventory dirty listener -> markDirty() ->
 * the chunk's dirty flag, so edits are always saved.
 */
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

    /** Custom label, or null for the default block name. */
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
