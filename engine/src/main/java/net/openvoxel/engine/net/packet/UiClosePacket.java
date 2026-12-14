package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: close a server-driven UI.
public final class UiClosePacket extends Packet {

    public int uiId;

    @Override public int id() { return Protocol.UI_CLOSE; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException { w.i32(uiId); }
    @Override public void read(Protocol.PayloadReader r) throws IOException { uiId = r.i32(); }
}
