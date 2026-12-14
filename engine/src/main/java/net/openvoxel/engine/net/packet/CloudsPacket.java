package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: sky cloud cover 0..255. The server ramps cover up before a storm
// and eases it back after; the client renders the layer and overcast sky.
public final class CloudsPacket extends Packet {

    public int cover;

    @Override public int id() { return Protocol.CLOUDS; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException { w.u8(cover); }
    @Override public void read(Protocol.PayloadReader r) throws IOException { cover = r.u8(); }
}
