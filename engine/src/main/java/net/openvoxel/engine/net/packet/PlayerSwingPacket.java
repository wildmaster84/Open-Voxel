package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// Arm swing. C to S is empty (the server knows who sent it); S to C carries
// the swinging entity id. The empty form is detected by "no bytes left".
public final class PlayerSwingPacket extends Packet {

    // 0 when this is the C to S form.
    public int entityId;

    @Override public int id() { return Protocol.PLAYER_SWING; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        if (entityId != 0) w.i32(entityId);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        entityId = r.hasMore() ? r.i32() : 0;
    }
}
