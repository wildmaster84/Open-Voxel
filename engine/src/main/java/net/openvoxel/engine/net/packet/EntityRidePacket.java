package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// Riding. C to S is empty (dismount request); S to C carries the vehicle id
// for the receiving player, 0 meaning dismounted.
public final class EntityRidePacket extends Packet {

    // 0 = dismounted, or the C to S form.
    public int vehicleId;

    @Override public int id() { return Protocol.ENTITY_RIDE; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        if (vehicleId != 0) w.i32(vehicleId);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        vehicleId = r.hasMore() ? r.i32() : 0;
    }
}
