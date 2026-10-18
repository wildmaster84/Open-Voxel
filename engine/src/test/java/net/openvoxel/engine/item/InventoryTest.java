package net.openvoxel.engine.item;

import net.openvoxel.engine.entity.FallingBlockEntity;
import net.openvoxel.engine.entity.PlayerEntity;
import net.openvoxel.engine.nbt.NbtCompound;
import net.openvoxel.engine.world.block.BlockType;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** Headless verification of Inventory semantics and entity wiring. */
public class InventoryTest {
    private static int failures = 0;

    private static void check(boolean cond, String what) {
        if (!cond) { failures++; System.out.println("FAIL: " + what); }
    }

    public static void main(String[] args) {
        ItemLoader.loadDefaults();
        ItemLoader.registerBlockItems();

        // ---- add(): merge into existing, then first empty, leftover ----
        Inventory inv = new Inventory(3);
        ItemStack stone = ItemFactory.create("block:stone").count(40).build();
        check(inv.add(stone) == 0, "all 40 stored");
        check(inv.get(0) != null && inv.get(0).count() == 40, "first slot holds 40");
        check(inv.add(ItemFactory.create("block:stone").count(30).build()) == 0,
                "merge + overflow fits");
        check(inv.get(0).count() == 64 && inv.get(1).count() == 6, "capped at maxStack, spilled");
        int left = inv.add(ItemFactory.create("block:dirt").count(200).build());
        check(left == 200 - 64, "leftover returned when full (" + left + ")"); // one free slot: 64 stored

        // custom data prevents merging
        Inventory inv2 = new Inventory(2);
        inv2.add(ItemFactory.create("book").name("A").build());
        inv2.add(ItemFactory.create("book").name("B").build());
        check(inv2.get(0) != null && inv2.get(1) != null && inv2.get(0).count() == 1,
                "named stacks don't merge");

        // ---- container filtering ----
        Inventory shelf = new Inventory(2, Set.of("book"), "bookshelf");
        check(!shelf.set(0, ItemFactory.create("block:stone").build()), "shelf rejects stone");
        check(shelf.set(0, ItemFactory.create("book").build()), "shelf takes book");
        check(shelf.add(ItemFactory.create("block:stone").build()) == 1, "add() respects filter");
        check(shelf.add(ItemFactory.create("book").canPlaceIn("potion_bag").build()) == 1,
                "canPlaceIn mismatch rejected");
        check(shelf.add(ItemFactory.create("book").canPlaceIn("bookshelf").build()) == 0,
                "canPlaceIn match accepted");

        // ---- queries + listener ----
        Inventory inv3 = new Inventory(2);
        check(inv3.isEmpty() && inv3.firstEmpty() == 0, "fresh inventory empty");
        AtomicInteger dirties = new AtomicInteger();
        inv3.setDirtyListener(dirties::incrementAndGet);
        inv3.setSilently(1, ItemFactory.create("book").build());
        check(!inv3.isEmpty() && inv3.firstEmpty() == 0, "slot 1 filled, 0 still empty");
        check(dirties.get() == 1, "dirty listener fired once");

        // ---- sparse NBT roundtrip ----
        Inventory src = new Inventory(5);
        src.setSilently(1, ItemFactory.create("book").name("Kept").build());
        src.setSilently(4, ItemFactory.create("block:stone").count(12).build());
        NbtCompound nbt = src.toNbt();
        check(nbt.getList("slots").size() == 2, "sparse encoding skips empties");
        Inventory dst = new Inventory(5);
        dst.fromNbt(nbt);
        check(dst.get(0) == null && dst.get(1) != null && "Kept".equals(dst.get(1).displayName())
                && dst.get(4) != null && dst.get(4).count() == 12, "roundtrip preserves slots");
        boolean threw = false;
        try { new Inventory(3).fromNbt(nbt); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "size mismatch rejected");

        // ---- entity wiring ----
        PlayerEntity player = new PlayerEntity();
        check(player.inventory().size() == PlayerEntity.DEFAULT_INVENTORY_SIZE,
                "player has UI-sized inventory");
        check(player.mainHand() == null && player.offHand() == null, "hands start empty");
        player.setMainHand(ItemFactory.create("block:stone").build());
        check(player.mainHand() != null && player.mainHand().material().block() == BlockType.STONE,
                "main hand holds stack");
        check(new FallingBlockEntity(0L).inventory().size() == 0, "falling block carries nothing");

        if (failures > 0) {
            System.out.println(failures + " FAILURES");
            System.exit(1);
        }
        System.out.println("InventoryTest OK");
    }
}
