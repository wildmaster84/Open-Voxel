package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: force the receiving client to this position. Bit 0 = respawn.
public final class SpawnPacket extends Packet {

    public double x, y, z;
    public int flags;

    public boolean isRespawn() { return (flags & 1) != 0; }

    @Override public int id() { return Protocol.SPAWN; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.f64(x).f64(y).f64(z).u8(flags);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        x = r.f64(); y = r.f64(); z = r.f64(); flags = r.u8();
    }
}
