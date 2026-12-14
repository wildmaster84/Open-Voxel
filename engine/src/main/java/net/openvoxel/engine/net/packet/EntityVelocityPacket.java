package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: mid-flight velocity correction for a tracked entity.
public final class EntityVelocityPacket extends Packet {

    public int entityId;
    public double vx, vy, vz;

    @Override public int id() { return Protocol.ENTITY_VELOCITY; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.i32(entityId).f64(vx).f64(vy).f64(vz);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        entityId = r.i32();
        vx = r.f64(); vy = r.f64(); vz = r.f64();
    }
}
