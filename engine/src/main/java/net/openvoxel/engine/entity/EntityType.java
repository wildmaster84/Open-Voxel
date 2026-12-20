package net.openvoxel.engine.entity;

public enum EntityType {
    PLAYER(0),
    FALLING_BLOCK(1),
    ITEM(2),
    DEBUG(3);

    public final int id;

    EntityType(int id) {
        this.id = id;
    }
}
