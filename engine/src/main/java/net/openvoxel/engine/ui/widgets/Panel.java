package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.ui.GLUIRenderer;

/**
 * Colored panel with optional border that acts as a CANVAS container
 * (UMG Canvas Panel): children are constructed with panel-relative
 * coordinates, move with the panel, and scale proportionally when the
 * panel is resized.
 *
 * Each child's fractions latch at first layout, against the panel's size
 * at the time the child was ADDED (children are authored against that
 * size; a parent may resize the panel before first layout runs). Once
 * latched, setBounds on a canvas child is overwritten by arrange() --
 * removeChild + addChild to move/resize one so the fractions re-capture.
 */
public class Panel extends Container {
    private float r, g, b, a;
    private float borderR = -1f, borderG, borderB, borderA, borderWidth;

    public Panel(float x, float y, float width, float height, float r, float g, float b, float a) {
        super(x, y, width, height);
        this.r = r; this.g = g; this.b = b; this.a = a;
    }

    public Panel withBorder(float width, float r, float g, float b, float a) {
        this.borderWidth = width;
        this.borderR = r; this.borderG = g; this.borderB = b; this.borderA = a;
        return this;
    }

    /** Stamp the fraction denominator at add time: canvas children are
     *  authored against the panel's CURRENT size, and a parent container
     *  may resize us before the first arrange runs. The child rect itself
     *  is still captured lazily in arrange() -- generated code setBounds()es
     *  children right after add. */
    @Override
    public <T extends Widget> T addChild(T w, float fillWeight) {
        super.addChild(w, fillWeight);
        Slot s = slots.get(w);
        s.pw = width;
        s.ph = height;
        return w;
    }

    @Override
    protected void arrange() {
        for (Widget child : children) {
            Slot s = slots.get(child);
            if (s == null) continue;
            if (!s.canvasInit) {
                float dw = s.pw > 0 ? s.pw : width;
                float dh = s.ph > 0 ? s.ph : height;
                s.fx = dw > 0 ? child.getX() / dw : 0;
                s.fy = dh > 0 ? child.getY() / dh : 0;
                s.fw = dw > 0 ? child.getWidth() / dw : 0;
                s.fh = dh > 0 ? child.getHeight() / dh : 0;
                s.canvasInit = true;
            }
            child.setBounds(x + s.fx * width, y + s.fy * height, s.fw * width, s.fh * height);
        }
    }

    @Override
    protected void renderWidget() {
        GLUIRenderer.drawPanel(x, y, width, height, r, g, b, a);
        if (borderR >= 0f) {
            GLUIRenderer.drawBorder(x, y, width, height, borderWidth, borderR, borderG, borderB, borderA);
        }
        super.renderWidget(); // arrange() + children
    }
}
