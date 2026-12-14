package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: an entity is gone (pickup, merge, despawn).
public final class EntityRemovePacket extends Packet {

    public int entityId;

    @Override public int id() { return Protocol.ENTITY_REMOVE; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException { w.i32(entityId); }
    @Override public void read(Protocol.PayloadReader r) throws IOException { entityId = r.i32(); }
}
