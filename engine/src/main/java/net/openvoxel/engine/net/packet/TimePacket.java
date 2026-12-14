package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: authoritative world clock in ticks (DAY_TICKS per in-game day).
// Clients advance locally between pushes and resync on each packet.
public final class TimePacket extends Packet {

    public long worldTicks;

    @Override public int id() { return Protocol.TIME; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException { w.u32(worldTicks); }
    @Override public void read(Protocol.PayloadReader r) throws IOException { worldTicks = r.u32(); }
}
