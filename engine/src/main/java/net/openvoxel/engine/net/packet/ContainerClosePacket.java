package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// Both ways: close a container window. The server echoes the client's close.
public final class ContainerClosePacket extends Packet {

    public int windowId;

    @Override public int id() { return Protocol.CONTAINER_CLOSE; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException { w.u16(windowId); }
    @Override public void read(Protocol.PayloadReader r) throws IOException { windowId = r.u16(); }
}
