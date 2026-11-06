package net.openvoxel.engine.ui.widgets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A widget that owns child widgets. Children are NOT added to the Screen;
 * the container renders and routes input to them recursively. Subclasses
 * (VBox, HBox) implement arrange() to lay children out inside the
 * container's rect every frame, so layout tracks window resizes at runtime.
 */
public class Container extends Widget {

    /** Per-child layout data within the container. */
    public static class Slot {
        /** 0 = auto (child keeps its desired size), >0 = share of leftover space. */
        public float fillWeight = 0;
        public float padL, padT, padR, padB;
        /** Cross-axis alignment: 0 fill, 1 start, 2 center, 3 end. */
        public int hAlign = 0, vAlign = 0;
        /** Canvas layout (Panel): child rect as fractions of the container,
         *  captured lazily from the child's construction rect. pw/ph stamp
         *  the panel size at addChild time -- the fraction denominator,
         *  since children are authored against that size and a parent may
         *  resize the panel before the first arrange runs. */
        public float fx, fy, fw, fh;
        public boolean canvasInit;
        public float pw, ph;
        /** Desired size latched at first layout (VBox/HBox): arrange clamps
         *  child bounds, so reading getWidth()/getHeight() back next frame
         *  would ratchet a one-time shrink into a permanent one. */
        public float dw, dh;
        public boolean desiredInit;

        public Slot weight(float w) { fillWeight = w; return this; }
        public Slot padding(float p) { padL = padT = padR = padB = p; return this; }
        public Slot padding(float lr, float tb) { padL = padR = lr; padT = padB = tb; return this; }
        public Slot align(int h, int v) { hAlign = h; vAlign = v; return this; }
    }

    protected final List<Widget> children = new ArrayList<>();
    protected final Map<Widget, Slot> slots = new LinkedHashMap<>();

    public Container(float x, float y, float width, float height) {
        super(x, y, width, height);
    }

    public <T extends Widget> T addChild(T w) {
        return addChild(w, 0f);
    }

    public <T extends Widget> T addChild(T w, float fillWeight) {
        children.add(w);
        slots.put(w, new Slot().weight(fillWeight));
        return w;
    }

    public Slot slot(Widget w) {
        return slots.get(w);
    }

    public void removeChild(Widget w) {
        children.remove(w);
        slots.remove(w);
    }

    public List<Widget> getChildren() {
        return children;
    }

    /** Lays out children inside this container's rect. Called every frame
     *  before rendering; keep it cheap and idempotent. */
    protected void arrange() {}

    @Override
    protected void renderWidget() {
        arrange();
        for (Widget child : children) {
            if (child.isVisible()) child.render();
        }
    }

    @Override
    public boolean onClick(float mouseX, float mouseY, int button) {
        for (int i = children.size() - 1; i >= 0; i--) {
            Widget child = children.get(i);
            if (child.isVisible() && child.contains(mouseX, mouseY)) {
                if (child.onClick(mouseX, mouseY, button)) return true;
            }
        }
        return false; // decorative container: the click is not consumed
    }

    @Override
    public void update(float mouseX, float mouseY) {
        super.update(mouseX, mouseY);
        for (Widget child : children) child.update(mouseX, mouseY);
    }

    @Override
    public boolean onScroll(float mouseX, float mouseY, double dy) {
        for (int i = children.size() - 1; i >= 0; i--) {
            if (children.get(i).onScroll(mouseX, mouseY, dy)) return true;
        }
        return false;
    }

    @Override
    public void collectTextFields(List<TextField> out) {
        super.collectTextFields(out);
        for (Widget child : children) child.collectTextFields(out);
    }

    @Override
    public <T extends Widget> void collectOf(Class<T> type, java.util.List<T> out) {
        super.collectOf(type, out);
        for (Widget child : children) child.collectOf(type, out);
    }
}
