package net.openvoxel.engine.ui.widgets;

/**
 * Base for all UI widgets. Owns a rectangle, handles hover/click routing.
 * Subclasses implement renderWidget() and onClick().
 */
public abstract class Widget {
    protected float x, y, width, height;
    protected boolean hovered;
    protected boolean visible = true;
    protected boolean enabled = true;
    /** Screen-controlled (e.g. server-list selection). No behavior in Widget. */
    protected boolean selected = false;

    protected Widget(float x, float y, float width, float height) {
        this.x = x; this.y = y;
        this.width = width; this.height = height;
    }

    public boolean contains(float px, float py) {
        return px >= x && px <= x + width && py >= y && py <= y + height;
    }

    /** Whether a point is inside this widget's CONTENT area — the rect
     *  the widget actually presents UI in. Same as contains() for most
     *  widgets; letterboxed containers (ScaleBox) override it to exclude
     *  the margin bands. Screens use this to decide whether an unconsumed
     *  click was "outside the UI" (e.g. a cursor-stack drop) or merely a
     *  miss between widgets, which must do nothing. */
    public boolean contentContains(float px, float py) {
        return contains(px, py);
    }

    /** True while the screen's mouse position is inside this widget
     *  (updated by update() in the screen's coordinate space). */
    public boolean isHovered() { return hovered; }

    /** Called every frame before render; updates hover state. */
    public void update(float mouseX, float mouseY) {
        hovered = visible && enabled && contains(mouseX, mouseY);
    }

    public final void render() {
        if (!visible) return;
        renderWidget();
    }

    protected abstract void renderWidget();

    /** Mouse click inside this widget (already hit-tested). */
    /** Click landed inside this widget's bounds. Returns true when the
     *  click was consumed — a false return lets the dispatcher treat the
     *  widget as transparent (clicks fall through to what's beneath, and
     *  a click consumed by nothing is "outside" for screens). */
    public boolean onClick(float mouseX, float mouseY, int button) { return false; }

    /** Mouse wheel while hovered. Returns true when consumed (scrollable). */
    public boolean onScroll(float mouseX, float mouseY, double dy) { return false; }

    // convenience passthroughs
    public boolean isVisible() { return visible; }
    public void setVisible(boolean v) { visible = v; }
    /** Repositions the widget (layout tools, responsive rebuilds). */
    public void setBounds(float nx, float ny, float nw, float nh) {
        x = nx; y = ny; width = nw; height = nh;
    }

    /** Collects this widget (if a TextField) and any nested ones; containers
     *  override to recurse so Screen input routing reaches boxed fields. */
    public void collectTextFields(java.util.List<TextField> out) {
        if (this instanceof TextField) out.add((TextField) this);
    }

    /** Deep-collects widgets of a type (self + descendants); containers
     *  override to recurse, same pattern as collectTextFields. */
    public <T extends Widget> void collectOf(Class<T> type, java.util.List<T> out) {
        if (type.isInstance(this)) out.add(type.cast(this));
    }
    public float getX() { return x; }
    public float getY() { return y; }
    public float getWidth() { return width; }
    public float getHeight() { return height; }
    public void setSelected(boolean s) { selected = s; }
}
