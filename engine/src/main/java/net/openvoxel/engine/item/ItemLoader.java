package net.openvoxel.engine.item;

import net.openvoxel.engine.world.block.BlockType;

/**
 * Item registry bootstrap. As of protocol v12 the SERVER owns the custom
 * item registry: materials are registered in server code (no items.json)
 * and pushed to clients at join via ITEM_REGISTRY. What stays here is the
 * one part both sides derive identically on their own: the implicit
 * place-block item per BlockType (deterministic ids at
 * BLOCK_ITEM_BASE + blockType.getId(), so the wire ids always agree).
 */
public final class ItemLoader {
    private static boolean blockItemsRegistered = false;

    /** Implicit place-block item per BlockType (except AIR); idempotent.
     *  Every entry point (client, server, builder, tests) calls this before
     *  touching the registry. */
    public static synchronized int registerBlockItems() {
        if (blockItemsRegistered) return 0;
        blockItemsRegistered = true;
        int n = 0;
        for (BlockType b : BlockType.values()) {
            if (b == BlockType.AIR) continue;
            Material.registerBlockItem(b);
            n++;
        }
        return n;
    }
}
