package net.openvoxel.engine.ui.widgets;

public abstract class Widget {
    protected float x, y, width, height;
    protected boolean hovered;
    protected boolean visible = true;
    protected boolean enabled = true;
    protected boolean selected = false;

    protected Widget(float x, float y, float width, float height) {
        this.x = x; this.y = y;
        this.width = width; this.height = height;
    }

    public boolean contains(float px, float py) {
        return px >= x && px <= x + width && py >= y && py <= y + height;
    }

    public boolean contentContains(float px, float py) {
        return contains(px, py);
    }

    public boolean isHovered() { return hovered; }

    public void update(float mouseX, float mouseY) {
        hovered = visible && enabled && contains(mouseX, mouseY);
    }

    public final void render() {
        if (!visible) return;
        renderWidget();
    }

    protected abstract void renderWidget();

    public boolean onClick(float mouseX, float mouseY, int button) { return false; }
    public boolean onScroll(float mouseX, float mouseY, double dy) { return false; }

    public boolean isVisible() { return visible; }
    public void setVisible(boolean v) { visible = v; }
    public void setBounds(float nx, float ny, float nw, float nh) {
        x = nx; y = ny; width = nw; height = nh;
    }

    public void collectTextFields(java.util.List<TextField> out) {
        if (this instanceof TextField) out.add((TextField) this);
    }

    public <T extends Widget> void collectOf(Class<T> type, java.util.List<T> out) {
        if (type.isInstance(this)) out.add(type.cast(this));
    }
    public float getX() { return x; }
    public float getY() { return y; }
    public float getWidth() { return width; }
    public float getHeight() { return height; }
    public void setSelected(boolean s) { selected = s; }
}
