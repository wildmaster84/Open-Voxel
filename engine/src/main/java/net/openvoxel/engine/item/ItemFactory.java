package net.openvoxel.engine.item;

import net.openvoxel.engine.nbt.NbtCompound;
import net.openvoxel.engine.nbt.NbtList;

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

    public ItemFactory name(String displayName) { data.putString("name", displayName); return this; }

    public ItemFactory lore(String... lines) {
        NbtList l = new NbtList();
        for (String s : lines) l.add(s);
        data.putList("lore", l);
        return this;
    }

    public ItemFactory color(int rgb) { data.putInt("color", rgb); return this; }

    public ItemFactory canPlaceIn(String... containerTags) {
        NbtList l = new NbtList();
        for (String s : containerTags) l.add(s);
        data.putList("canPlaceIn", l);
        return this;
    }

    public ItemFactory data(String key, String value) { data.putString(key, value); return this; }
    public ItemFactory data(String key, int value)    { data.putInt(key, value); return this; }
    public ItemFactory data(String key, long value)   { data.putLong(key, value); return this; }
    public ItemFactory data(String key, double value) { data.putDouble(key, value); return this; }
    public ItemFactory data(String key, NbtCompound value) { data.putCompound(key, value); return this; }
    public ItemFactory data(String key, NbtList value)     { data.putList(key, value); return this; }

    public ItemStack build() { return new ItemStack(material, count, data.copy()); }
}
