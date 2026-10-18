package net.openvoxel.engine.item;

import net.openvoxel.engine.nbt.NbtCompound;
import net.openvoxel.engine.nbt.NbtList;

/**
 * Fluent NBT-driven stack creation:
 *   ItemFactory.create("book").name("Tome of Flow").lore("vol. 1").color(0x55FF55).build()
 * Unknown material names fail fast — a typo'd item is a content bug, not a
 * runtime surprise.
 */
public final class ItemFactory {
    private final Material material;
    private int count = 1;
    private final NbtCompound data = new NbtCompound();

    private ItemFactory(Material material) { this.material = material; }

    public static ItemFactory create(String materialName) {
        Material m = Material.byName(materialName);
        if (m == null) throw new IllegalArgumentException("unknown item: " + materialName);
        return new ItemFactory(m);
    }

    public static ItemFactory create(Material material) { return new ItemFactory(material); }

    public ItemFactory count(int c) { count = c; return this; }

    /** Custom display name (overrides the material name). */
    public ItemFactory name(String displayName) { data.putString("name", displayName); return this; }

    /** Tooltip lines. */
    public ItemFactory lore(String... lines) {
        NbtList l = new NbtList();
        for (String s : lines) l.add(s);
        data.putList("lore", l);
        return this;
    }

    /** RGB tint. */
    public ItemFactory color(int rgb) { data.putInt("color", rgb); return this; }

    /** Restricts which containers (by tag) this stack may be placed in. */
    public ItemFactory canPlaceIn(String... containerTags) {
        NbtList l = new NbtList();
        for (String s : containerTags) l.add(s);
        data.putList("canPlaceIn", l);
        return this;
    }

    /** Arbitrary custom data — the NBT-driven escape hatch. */
    public ItemFactory data(String key, String value) { data.putString(key, value); return this; }
    public ItemFactory data(String key, int value)    { data.putInt(key, value); return this; }
    public ItemFactory data(String key, long value)   { data.putLong(key, value); return this; }
    public ItemFactory data(String key, double value) { data.putDouble(key, value); return this; }
    public ItemFactory data(String key, NbtCompound value) { data.putCompound(key, value); return this; }
    public ItemFactory data(String key, NbtList value)     { data.putList(key, value); return this; }

    public ItemStack build() { return new ItemStack(material, count, data.copy()); }
}
