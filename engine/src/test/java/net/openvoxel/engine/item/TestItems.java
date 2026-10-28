package net.openvoxel.engine.item;

import java.util.Set;

/** Test fixture: the custom materials the production server registers in
 *  ServerItems (v12: items live in code, not items.json). Tests register
 *  them directly since the engine module doesn't see the server module. */
public final class TestItems {
    private TestItems() {}

    public static synchronized void ensure() {
        if (Material.byName("book") != null) return;
        Material.register("book", 0, null, "textures/items/book.png", 16,
                Set.of("book"), Material.Behavior.NONE, null, false);
        Material.register("potion", 0, null, "textures/items/potion.png", 16,
                Set.of("potion"), Material.Behavior.NONE, null, false);
    }
}
