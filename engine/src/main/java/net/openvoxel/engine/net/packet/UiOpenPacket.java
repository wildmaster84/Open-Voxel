package net.openvoxel.engine.net.packet;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import net.openvoxel.engine.net.Protocol;

// S to C: server-driven declarative UI (v9). The server sends data, never
// layout logic; everything is capped and unknown element types are dropped.
//
// Element is a neutral carrier - the client maps it onto its own widget
// type, so this packet has no dependency on client UI classes.
public final class UiOpenPacket extends Packet {

    public static final class Element {
        public int type;
        public String id = "";
        public String text = "";
        public String value = "";
        public String extra = "";
        public int x, y, w, h;
        public String windowId = "";
        // 0xRRGGBB text color, -1 = theme default (v15).
        public int color = -1;
    }

    public int uiId;
    public String title = "";
    public int widthPct, heightPct;
    public final List<Element> elements = new ArrayList<>();

    @Override public int id() { return Protocol.UI_OPEN; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.i32(uiId).utf(title).u8(widthPct).u8(heightPct).u8(elements.size());
        for (Element e : elements) {
            w.u8(e.type).utf(e.id).utf(e.text).utf(e.value).utf(e.extra)
             .u8(e.x).u8(e.y).u8(e.w).u8(e.h).utf(e.windowId).i32(e.color);
        }
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        uiId = r.i32();
        title = r.utf();
        widthPct = r.u8();
        heightPct = r.u8();
        int count = Math.min(r.u8(), Protocol.UI_MAX_ELEMENTS);
        elements.clear();
        for (int i = 0; i < count; i++) {
            Element e = new Element();
            e.type = r.u8();
            e.id = r.utf();
            e.text = r.utf();
            e.value = r.utf();
            e.extra = r.utf();
            e.x = r.u8(); e.y = r.u8(); e.w = r.u8(); e.h = r.u8();
            e.windowId = r.utf();
            e.color = r.i32();
            elements.add(e);
        }
    }
}
