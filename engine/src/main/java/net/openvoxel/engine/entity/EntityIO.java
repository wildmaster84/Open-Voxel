package net.openvoxel.engine.entity;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import net.openvoxel.engine.nbt.NbtCompound;

public final class EntityIO {

    public static final int MAGIC = 0x4F564554; // 'OVET'
    public static final int VERSION = 3;

    private EntityIO() {}

    public static void write(DataOutputStream out, Entity e) throws IOException {
        e.toNbt().write(out);
    }

    public static Entity read(DataInputStream in) throws IOException {
        return Entity.fromNbt(NbtCompound.read(in));
    }
}
