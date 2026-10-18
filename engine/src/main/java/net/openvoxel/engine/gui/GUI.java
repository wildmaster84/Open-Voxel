package net.openvoxel.engine.gui;

public abstract class GUI {

    public void onOpen() {}

    public abstract void onTick(long tickDelta);

    public abstract void render();

    public void onMouseClick(int x, int y, int button) {}

    /** Mouse wheel (cursor position + vertical delta). */
    public void onScroll(int x, int y, double dy) {}

    public void onKeyPress(int key) {}

    /** Unicode text input (GLFW char callback) — used by TextField widgets. */
    public void onCharTyped(int codepoint) {}

    public void onClose() {}
}
