package net.openvoxel.engine.entity;

/**
 * Stable ids for entity kinds. Wire ids (protocol) and save ids must
 * never be reordered — append only.
 */
public enum EntityType {
    PLAYER(0),
    FALLING_BLOCK(1),
    ITEM(2); // ground drop: a single ItemStack resting in the world
    // Future: ZOMBIE(3), SHEEP(4), ...

    /** Wire/save id. */
    public final int id;

    EntityType(int id) {
        this.id = id;
    }
}
