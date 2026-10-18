package net.openvoxel.engine.item;

import net.openvoxel.engine.nbt.NbtCompound;
import net.openvoxel.engine.nbt.NbtList;
import net.openvoxel.engine.world.block.BlockType;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Headless verification of NBT, Material registry, ItemStack and ItemFactory. */
public class ItemStackTest {
    private static int failures = 0;

    private static void check(boolean cond, String what) {
        if (!cond) { failures++; System.out.println("FAIL: " + what); }
    }

    public static void main(String[] args) throws Exception {
        // ---- NBT roundtrip, every type ----
        NbtCompound inner = new NbtCompound().putString("k", "v").putInt("n", 7);
        NbtList strings = new NbtList().add("a").add("b");
        NbtList ints = new NbtList().add(1).add(2).add(3);
        NbtCompound src = new NbtCompound()
                .putByte("b", 5).putInt("i", -42).putLong("l", 1L << 40)
                .putFloat("f", 0.5f).putDouble("d", Math.PI)
                .putByteArray("ba", new byte[]{1, 2, 3})
                .putString("s", "hello")
                .putList("ls", strings).putList("li", ints)
                .putCompound("c", inner);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        src.write(new DataOutputStream(bos));
        NbtCompound back = NbtCompound.read(new DataInputStream(new ByteArrayInputStream(bos.toByteArray())));
        check(back.getInt("i", 0) == -42, "int roundtrip");
        check(back.getLong("l", 0) == 1L << 40, "long roundtrip");
        check(back.getDouble("d", 0) == Math.PI, "double roundtrip");
        check("hello".equals(back.getString("s")), "string roundtrip");
        check(back.getByteArray("ba").length == 3, "byte array roundtrip");
        check(back.getList("ls").getString(1).equals("b"), "string list roundtrip");
        check(back.getList("li").getInt(2) == 3, "int list roundtrip");
        check(back.getCompound("c").getInt("n", 0) == 7, "nested compound roundtrip");
        check(src.contentEquals(back), "deep contentEquals");
        check(src.copy().contentEquals(src), "deep copy equal");

        // ---- loader + registry ----
        int loaded = ItemLoader.loadDefaults();
        check(loaded >= 2, "loadDefaults registers bundled items (got " + loaded + ")");
        Material book = Material.byName("book");
        check(book != null && book.maxStack() == 16 && book.tags().contains("book"), "book definition");
        check(Material.byId(book.id()) == book, "byId/byName agree");

        // explicit duplicate name must throw
        boolean threw = false;
        try { Material.register("book", 0, null, null, 64, Set.of(), null, null, false); }
        catch (IllegalArgumentException e) { threw = true; }
        check(threw, "duplicate item name rejected");

        // ---- block item bridge ----
        ItemLoader.registerBlockItems();
        Material stone = Material.byName("block:stone");
        check(stone != null, "block:stone registered");
        check(stone.behavior() == Material.Behavior.PLACE_BLOCK
                && "STONE".equals(stone.behaviorTarget()) && stone.block() == BlockType.STONE,
                "block item behavior + link");
        check(stone.id() == Material.BLOCK_ITEM_BASE + BlockType.STONE.getId(), "block item id scheme");

        // ---- factory + stack data ----
        ItemStack tome = ItemFactory.create("book")
                .name("Tome of Flow").lore("vol. 1", "do not wet")
                .color(0x55FF55).data("pages", 12).build();
        check("Tome of Flow".equals(tome.displayName()), "custom display name");
        check(tome.lore().equals(List.of("vol. 1", "do not wet")), "lore lines");
        check(tome.color(0) == 0x55FF55, "color");
        check(tome.data().getInt("pages", 0) == 12, "custom data");

        ItemStack plain = ItemFactory.create("book").build();
        check("book".equals(plain.displayName()), "default display name");
        check(!tome.isStackableWith(plain), "custom data breaks stackability");
        check(plain.isStackableWith(ItemFactory.create("book").build()), "identical stacks mergeable");

        // ---- stack wire roundtrip ----
        ItemStack revived = ItemStack.fromNbt(tome.toNbt());
        check(revived != null && revived.material() == tome.material()
                && revived.isStackableWith(tome), "stack NBT roundtrip");

        // ---- container filtering, both directions ----
        ItemStack potion = ItemFactory.create("potion").build();
        check(potion.fitsContainer(Set.of("potion"), null), "potion fits potion container");
        check(!potion.fitsContainer(Set.of("book"), null), "potion rejected by book container");
        check(potion.fitsContainer(Set.of(), null), "unrestricted container takes anything");
        ItemStack restricted = ItemFactory.create("potion").canPlaceIn("potion_bag").build();
        check(restricted.fitsContainer(Set.of("potion"), "potion_bag"), "canPlaceIn match");
        check(!restricted.fitsContainer(Set.of("potion"), "chest"), "canPlaceIn mismatch");

        if (failures > 0) {
            System.out.println(failures + " FAILURES");
            System.exit(1);
        }
        System.out.println("ItemStackTest OK");
    }
}
