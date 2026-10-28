package net.openvoxel.engine.item;

import java.util.List;
import java.util.Set;

/**
 * Headless verification of the v12 server-synced registry semantics:
 * identical pushes are no-ops, a different server's push REPLACES the
 * set (switching servers must not collide with stale local ids), and
 * leaving restores the local baseline. Block items are never touched.
 */
public class MaterialRegistryTest {
    private static int failures = 0;

    private static void check(boolean cond, String what) {
        if (!cond) { failures++; System.out.println("FAIL: " + what); }
        else System.out.println("ok: " + what);
    }

    private static Material.SyncedDef def(String name, int id, String texture, int maxStack,
                                          Set<String> tags) {
        return new Material.SyncedDef(name, id, null, texture, maxStack, tags,
                Material.Behavior.NONE, null, false);
    }

    public static void main(String[] args) {
        // Baseline: the local (integrated-server style) registrations.
        TestItems.ensure();
        Material book = Material.byName("book");
        Material potion = Material.byName("potion");
        check(book != null && book.id() == 1, "book registers at id 1");
        check(potion != null && potion.id() == 2, "potion registers at id 2");

        // 1. Identical push (integrated server shares this JVM): no-op,
        //    same instances survive.
        Material.applySyncedRegistry(List.of(
                def("book", 1, "textures/items/book.png", 16, Set.of("book")),
                def("potion", 2, "textures/items/potion.png", 16, Set.of("potion"))));
        check(Material.byName("book") == book, "identical push keeps instances");
        check(Material.byId(1) == book, "identical push keeps ids");

        // 2. Different server (the 2026-10-24 crash): its registry has
        //    'computer' at id 1 where the local baseline has 'book'.
        //    The push is authoritative — no throw, the set is replaced.
        Material.applySyncedRegistry(List.of(
                def("computer", 1, "icons/computer.png", 1, Set.of()),
                def("book", 2, "textures/items/book.png", 16, Set.of("book")),
                def("potion", 3, "textures/items/potion.png", 16, Set.of("potion"))));
        check(Material.byId(1) != null && Material.byId(1).itemName().equals("computer"),
                "different server's push replaces the set (no collision throw)");
        check(Material.byName("book") != null && Material.byName("book").id() == 2,
                "server's ids win for the session");

        // 3. Leaving the server restores the local baseline exactly.
        Material.clearSyncedRegistry();
        check(Material.byId(1) == book, "baseline book restored at id 1");
        check(Material.byId(2) == potion, "baseline potion restored at id 2");
        check(Material.byName("computer") == null, "synced material dropped on leave");

        // 4. Block items are never part of a push and survive it untouched.
        ItemLoader.registerBlockItems();
        Material stone = Material.byName("block:stone");
        check(stone != null, "block item registered");
        Material.applySyncedRegistry(List.of(def("computer", 1, "icons/computer.png", 1, Set.of())));
        check(Material.byName("block:stone") == stone,
                "block items survive a registry push");
        Material.clearSyncedRegistry();
        check(Material.byName("block:stone") == stone,
                "block items survive a registry clear");

        System.out.println(failures == 0 ? "MaterialRegistryTest: ALL PASS"
                : "MaterialRegistryTest: " + failures + " FAILURES");
        if (failures > 0) System.exit(1);
    }
}
