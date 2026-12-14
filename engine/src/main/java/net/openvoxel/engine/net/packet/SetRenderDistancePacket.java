package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// C to S: the client's effective render distance, so the server streams
// and prunes chunks in lockstep with what the client actually holds.
public final class SetRenderDistancePacket extends Packet {

    public int distance;

    @Override public int id() { return Protocol.SET_RENDER_DISTANCE; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException { w.u8(distance); }
    @Override public void read(Protocol.PayloadReader r) throws IOException { distance = r.u8(); }
}
