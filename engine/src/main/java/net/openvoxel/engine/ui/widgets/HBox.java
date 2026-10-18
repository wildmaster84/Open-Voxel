package net.openvoxel.engine.ui.widgets;

/**
 * Stacks children left-to-right. Weight-0 children keep their own width
 * (desired size); weight > 0 children split the leftover width by weight.
 * vAlign controls each child's height within its slot (0 fill, 1 top,
 * 2 center, 3 bottom).
 */
public class HBox extends Container {

    public HBox(float x, float y, float width, float height) {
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
            fixed += s.padL + s.padR;
            if (s.fillWeight > 0) weights += s.fillWeight;
            else fixed += s.dw;
        }
        float remaining = Math.max(0, width - fixed);

        float cursor = x;
        for (Widget child : children) {
            if (!child.isVisible()) continue;
            Slot s = slots.get(child);
            float cw = s.fillWeight > 0 && weights > 0
                    ? remaining * s.fillWeight / weights
                    : s.dw;
            float availH = height - s.padT - s.padB;
            float ch = availH, cy = y + s.padT;
            if (s.vAlign != 0) { // not fill: keep desired height, align it
                ch = Math.min(s.dh, availH);
                if (s.vAlign == 2) cy += (availH - ch) / 2f;
                else if (s.vAlign == 3) cy += availH - ch;
            }
            child.setBounds(cursor + s.padL, cy, cw, ch);
            cursor += s.padL + cw + s.padR;
        }
    }
}
