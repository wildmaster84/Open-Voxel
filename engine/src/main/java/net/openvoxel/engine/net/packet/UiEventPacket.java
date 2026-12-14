package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// C to S: a UI interaction report. action is one of
// "click" | "text" | "toggle" | "change" | "close".
public final class UiEventPacket extends Packet {

    public int uiId;
    public String elementId = "";
    public String action = "";
    public String value = "";

    @Override public int id() { return Protocol.UI_EVENT; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.i32(uiId).utf(elementId).utf(action).utf(value);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        uiId = r.i32();
        elementId = r.utf();
        action = r.utf();
        value = r.utf();
    }
}
