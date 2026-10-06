package engine.entity;

/**
 * Stable ids for entity kinds. Wire ids (protocol) and save ids must
 * never be reordered — append only.
 */
public enum EntityType {
    PLAYER(0),
    FALLING_BLOCK(1);
    // Future: ZOMBIE(1), SHEEP(2), ...

    /** Wire/save id. */
    public final int id;

    EntityType(int id) {
        this.id = id;
    }
}
