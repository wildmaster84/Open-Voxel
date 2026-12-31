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
        // ---- v16 widget options ----
        /** Background color "#RRGGBB[AA]"; "" = theme default (button/toggle/choice). */
        public String bgColor = "";
        /** Hover background color "#RRGGBB[AA]"; "" = theme default. */
        public String hoverColor = "";
        /** Text scale in percent, 50..250; 100 = default. */
        public int textScale = 100;
        /** Label text alignment: 0 left, 1 center, 2 right. */
        public int align = 0;
        /** Container child fill weight, 0..100 (0 = desired size). */
        public int weight = 0;
        /** Container child padding in px, 0..64 (all sides). */
        public int pad = 0;
        /** Container child cross-axis alignment: 0 fill, 1 start, 2 center, 3 end. */
        public int crossAlign = 0;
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
             .u8(e.x).u8(e.y).u8(e.w).u8(e.h).utf(e.windowId).i32(e.color)
             .utf(e.bgColor).utf(e.hoverColor)
             .u8(e.textScale).u8(e.align).u8(e.weight).u8(e.pad).u8(e.crossAlign);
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
            e.bgColor = r.utf();
            e.hoverColor = r.utf();
            e.textScale = r.u8();
            e.align = r.u8();
            e.weight = r.u8();
            e.pad = r.u8();
            e.crossAlign = r.u8();
            elements.add(e);
        }
    }
}
