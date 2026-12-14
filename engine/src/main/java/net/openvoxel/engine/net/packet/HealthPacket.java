package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: authoritative health + death flag.
public final class HealthPacket extends Packet {

    public float health;
    public boolean dead;

    @Override public int id() { return Protocol.HEALTH; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.f32(health).u8(dead ? 1 : 0);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        health = r.f32();
        dead = r.u8() != 0;
    }
}
