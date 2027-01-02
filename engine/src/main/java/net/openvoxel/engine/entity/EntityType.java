package net.openvoxel.engine.entity;

import java.util.function.Function;

import net.openvoxel.engine.nbt.NbtCompound;

public enum EntityType {
    PLAYER(0, nbt -> new PlayerEntity()),
    FALLING_BLOCK(1, FallingBlockEntity::fromNbt),
    ITEM(2, ItemEntity::fromNbt),
    DEBUG(3, nbt -> new DebugEntity());

    public final int id;
    private final Function<NbtCompound, Entity> factory;

    EntityType(int id, Function<NbtCompound, Entity> factory) {
        this.id = id;
        this.factory = factory;
    }

    public Entity create(NbtCompound nbt) {
        return factory.apply(nbt);
    }

    private static final EntityType[] BY_ID = new EntityType[values().length];

    static {
        for (EntityType type : values()) BY_ID[type.id] = type;
    }

    public static EntityType fromId(int id) {
        return id < 0 || id >= BY_ID.length ? null : BY_ID[id];
    }
}
