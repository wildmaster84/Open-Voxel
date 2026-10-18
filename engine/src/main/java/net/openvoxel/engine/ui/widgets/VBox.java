package net.openvoxel.engine.ui.widgets;

/**
 * Stacks children top-to-bottom. Weight-0 children keep their own height
 * (desired size); weight > 0 children split the leftover height by weight.
 * hAlign controls each child's width within its slot (0 fill, 1 left,
 * 2 center, 3 right).
 */
public class VBox extends Container {

    public VBox(float x, float y, float width, float height) {
        super(x, y, width, height);
    }

    @Override
    protected void arrange() {
        // Latch each child's desired size the first time we see it. The
        // clamps below overwrite child bounds, so reading getWidth()/
        // getHeight() back next frame would ratchet a one-time shrink
        // into a permanent one (arrange must stay idempotent).
        for (Widget child : children) {
            Slot s = slots.get(child);
            if (!s.desiredInit) {
                s.dw = child.getWidth();
                s.dh = child.getHeight();
                s.desiredInit = true;
            }
        }
        float fixed = 0, weights = 0;
        for (Widget child : children) {
            if (!child.isVisible()) continue;
            Slot s = slots.get(child);
            fixed += s.padT + s.padB;
            if (s.fillWeight > 0) weights += s.fillWeight;
            else fixed += s.dh;
        }
        float remaining = Math.max(0, height - fixed);

        float cursor = y;
        for (Widget child : children) {
            if (!child.isVisible()) continue;
            Slot s = slots.get(child);
            float ch = s.fillWeight > 0 && weights > 0
                    ? remaining * s.fillWeight / weights
                    : s.dh;
            float availW = width - s.padL - s.padR;
            float cw = availW, cx = x + s.padL;
            if (s.hAlign != 0) { // not fill: keep desired width, align it
                cw = Math.min(s.dw, availW);
                if (s.hAlign == 2) cx += (availW - cw) / 2f;
                else if (s.hAlign == 3) cx += availW - cw;
            }
            child.setBounds(cx, cursor + s.padT, cw, ch);
            cursor += s.padT + ch + s.padB;
        }
    }
}
