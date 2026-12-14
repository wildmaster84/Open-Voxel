package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: a container window opened. Contents follow via INVENTORY_SYNC.
public final class ContainerOpenPacket extends Packet {

    public int windowId;
    public String title = "";
    public int size;

    @Override public int id() { return Protocol.CONTAINER_OPEN; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.u16(windowId).utf(title).u16(size);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        windowId = r.u16();
        title = r.utf();
        size = Math.min(r.u16(), Protocol.MAX_INVENTORY_SLOTS);
    }
}
