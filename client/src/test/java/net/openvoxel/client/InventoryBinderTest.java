package net.openvoxel.client;

/** Headless sanity test for InventoryBinder's slotId grammar -> wire-slot
 *  mapping. main()-style (no JUnit in this module), run manually:
 *    java -cp client/target/classes;engine/target/classes net.openvoxel.client.InventoryBinderTest
 *  Only pure statics are exercised (no GL, no engine state). */
public final class InventoryBinderTest {

    private static int failures = 0;

    private static void check(String name, int expected, int actual) {
        if (expected == actual) {
            System.out.println("PASS  " + name);
        } else {
            System.out.println("FAIL  " + name + "  expected=" + expected + " actual=" + actual);
            failures++;
        }
    }

    public static void main(String[] args) {
        // --- no window open (window 0 = player inventory) ---
        check("player:0 no window", 0, InventoryBinder.wireSlot("player:0", 0, 0));
        check("player:39 no window", 39, InventoryBinder.wireSlot("player:39", 0, 0));
        check("container:0 no window", -1, InventoryBinder.wireSlot("container:0", 0, 0));
        check("main_hand no window", 0xFFFE, InventoryBinder.wireSlot("main_hand", 0, 0));
        check("off_hand no window", 0xFFFF, InventoryBinder.wireSlot("off_hand", 0, 0));

        // --- container window open (27 slots): container 0..26, player 27..66 ---
        check("container:0 window", 0, InventoryBinder.wireSlot("container:0", 1, 27));
        check("container:26 window", 26, InventoryBinder.wireSlot("container:26", 1, 27));
        check("container:27 past mirror", -1, InventoryBinder.wireSlot("container:27", 1, 27));
        check("player:0 window", 27, InventoryBinder.wireSlot("player:0", 1, 27));
        check("player:39 window", 66, InventoryBinder.wireSlot("player:39", 1, 27));
        check("main_hand window", 0xFFFE, InventoryBinder.wireSlot("main_hand", 1, 27));
        check("off_hand window", 0xFFFF, InventoryBinder.wireSlot("off_hand", 1, 27));

        // --- bad grammar: unbound, never a valid wire id ---
        check("null", -1, InventoryBinder.wireSlot(null, 0, 0));
        check("empty", -1, InventoryBinder.wireSlot("", 0, 0));
        check("blank", -1, InventoryBinder.wireSlot("   ", 0, 0));
        check("missing index", -1, InventoryBinder.wireSlot("player:", 0, 0));
        check("negative index", -1, InventoryBinder.wireSlot("player:-1", 0, 0));
        check("non-numeric", -1, InventoryBinder.wireSlot("player:abc", 0, 0));
        check("overflow length", -1, InventoryBinder.wireSlot("player:999999999999", 0, 0));
        check("unknown prefix", -1, InventoryBinder.wireSlot("hotbar:3", 0, 0));
        check("bare number", -1, InventoryBinder.wireSlot("12", 0, 0));

        // --- whitespace is tolerated (builder fields) ---
        check("trimmed", 5, InventoryBinder.wireSlot("  player:5  ", 0, 0));

        if (failures > 0) {
            System.out.println(failures + " FAILURES");
            System.exit(1);
        }
        System.out.println("all checks passed");
    }
}
