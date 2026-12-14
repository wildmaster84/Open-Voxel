package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// C to S: an inventory click. action is a Protocol.CLICK_* constant.
public final class SlotClickPacket extends Packet {

    public int windowId;
    public int slotId;
    public int action;

    @Override public int id() { return Protocol.SLOT_CLICK; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.u16(windowId).u16(slotId).u8(action);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        windowId = r.u16();
        slotId = r.u16();
        action = r.u8();
    }
}
