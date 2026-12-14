package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: update one element in place. Bit 0 of flags = text follows,
// bit 1 = value follows. A null field means "unchanged".
public final class UiUpdatePacket extends Packet {

    public static final int FLAG_TEXT = 1;
    public static final int FLAG_VALUE = 2;

    public int uiId;
    public String elementId = "";
    public int flags;
    public String text;
    public String value;

    @Override public int id() { return Protocol.UI_UPDATE; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        int f = flags;
        if (text != null) f |= FLAG_TEXT;
        if (value != null) f |= FLAG_VALUE;
        w.i32(uiId).utf(elementId).u8(f);
        if ((f & FLAG_TEXT) != 0) w.utf(text == null ? "" : text);
        if ((f & FLAG_VALUE) != 0) w.utf(value == null ? "" : value);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        uiId = r.i32();
        elementId = r.utf();
        flags = r.u8();
        text = (flags & FLAG_TEXT) != 0 ? r.utf() : null;
        value = (flags & FLAG_VALUE) != 0 ? r.utf() : null;
    }
}
