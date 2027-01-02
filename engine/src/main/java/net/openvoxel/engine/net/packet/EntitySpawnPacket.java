package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.entity.Entity;
import net.openvoxel.engine.nbt.NbtCompound;
import net.openvoxel.engine.net.Protocol;

public final class EntitySpawnPacket extends Packet {

    public NbtCompound entity;

    public EntitySpawnPacket() {}

    public EntitySpawnPacket(Entity e) {
        this.entity = e.toNbt();
    }

    @Override public int id() { return Protocol.ENTITY_SPAWN; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        if (entity == null) throw new IOException("ENTITY_SPAWN without entity data");
        entity.write(w.out());
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        entity = NbtCompound.read(r.in());
    }
}
