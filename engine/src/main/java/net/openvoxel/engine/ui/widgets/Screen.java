package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.UIManager;

import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * A GUI built from widgets. Subclasses add widgets in build(), and this class
 * handles rendering, hover updates and click routing — no per-menu hit-test code.
 */
public abstract class Screen extends net.openvoxel.engine.gui.GUI {
    protected final Camera camera; // null for menu screens (no world loaded)
    protected int windowWidth;
    protected int windowHeight;

    private final List<Widget> widgets = new ArrayList<>();

    protected Screen(Camera camera) {
        this.camera = camera;
        int[] s = currentSize(); // window coords, like every other UI consumer
        this.windowWidth = s[0];
        this.windowHeight = s[1];
    }

    /** Menu-mode screen: no camera/world. Size tracks the framebuffer. */
    protected Screen(int width, int height) {
        this.camera = null;
        this.windowWidth = width;
        this.windowHeight = height;
    }

    private int[] currentSize() {
        // UI layout, projection and mouse all live in WINDOW coordinates.
        // The framebuffer can be larger (DPI-scaled displays), and the mouse
        // (glfwGetCursorPos) is window-space — sizing from the framebuffer
        // desyncs every hitbox from what the user sees. The camera keeps
        // framebuffer size for the 3D pass; that's the only consumer that
        // should use it.
        int[] w = new int[1], h = new int[1];
        GLFW.glfwGetWindowSize(UIManager.get().getWindow(), w, h);
        return new int[]{w[0], h[0]};
    }

    protected <T extends Widget> T add(T widget) {
        widgets.add(widget);
        return widget;
    }

    /** Widgets of a given type, for in-place updates (e.g. selection).
     *  Public: runtime binders (client inventory) walk foreign screens. */
    public <T extends Widget> java.util.List<T> widgetsOf(Class<T> type) {
        java.util.List<T> out = new java.util.ArrayList<>();
        for (Widget w : widgets) w.collectOf(type, out);
        return out;
    }

    /** Build widgets once. Called on first render (GL context ready). */
    protected abstract void build(float w, float h);

    private boolean built = false;

    @Override
    public void onOpen() {
        if (camera != null) camera.getInputHandler().paused = true;
    }

    @Override
    public void onTick(long tickDelta) {
        int[] size = currentSize();
        if (windowWidth != size[0] || windowHeight != size[1]) {
            windowWidth = size[0];
            windowHeight = size[1];
            widgets.clear();
            built = false; // rebuild layout on resize
        }
    }

    @Override
    public void render() {
        if (!built) {
            build(windowWidth, windowHeight);
            built = true;
        }

        GLUIRenderer.setup2DRendering(windowWidth, windowHeight);

        double[] mx = new double[1], my = new double[1];
        GLFW.glfwGetCursorPos(UIManager.get().getWindow(), mx, my);

        for (Widget w : widgets) {
            w.update((float) mx[0], (float) my[0]);
            w.render();
        }

        GLUIRenderer.restore3DRendering();
    }

    @Override
    public void onMouseClick(int x, int y, int button) {
        // Focus follows the click for text fields: unfocus everything, then
        // let normal dispatch re-focus the hit field (TextField.onClick).
        // A raw-coords contains() pre-pass here can't work -- fields nested
        // in a ScaleBox have DESIGN-space bounds, and only the dispatch path
        // inverse-maps the click into each field's local space.
        java.util.List<TextField> fields = new java.util.ArrayList<>();
        for (Widget w : widgets) w.collectTextFields(fields);
        for (TextField tf : fields) {
            tf.setFocused(false);
        }
        for (int i = widgets.size() - 1; i >= 0; i--) {
            Widget w = widgets.get(i);
            // Non-consuming widgets are click-transparent: a full-window
            // layout root (ScaleBox) never swallows a click that lands on
            // nothing inside it.
            if (w.isVisible() && w.contains(x, y) && w.onClick(x, y, button)) {
                return;
            }
        }
        // The click landed on no widget — the "outside" area of the
        // screen. Inventory screens use this to throw the cursor stack
        // into the world (InventoryBinder wires the hook).
        java.util.function.IntConsumer hook = outsideClickHook;
        // ...but "outside" means outside the screen's CONTENT area, not
        // merely unconsumed: a miss in the gap between slots is still
        // inside the UI window and must do nothing (MC rule). Only a
        // click beyond every root widget's content rect is outside.
        if (hook != null) {
            boolean inside = false;
            for (Widget w : widgets) {
                if (w.isVisible() && w.contentContains(x, y)) { inside = true; break; }
            }
            if (!inside) hook.accept(button);
        }
    }

    /** Fired when a click lands outside every widget of this screen. */
    public java.util.function.IntConsumer outsideClickHook;

    @Override
    public void onScroll(int x, int y, double dy) {
        for (int i = widgets.size() - 1; i >= 0; i--) {
            if (widgets.get(i).onScroll(x, y, dy)) return;
        }
    }

    @Override
    public void onKeyPress(int key) {
        java.util.List<TextField> fields = new java.util.ArrayList<>();
        for (Widget w : widgets) w.collectTextFields(fields);
        for (TextField tf : fields) {
            if (tf.keyPress(key)) return;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            close();
        }
    }

    @Override
    public void onCharTyped(int codepoint) {
        java.util.List<TextField> fields = new java.util.ArrayList<>();
        for (Widget w : widgets) w.collectTextFields(fields);
        for (TextField tf : fields) {
            tf.charTyped(codepoint);
        }
    }

    @Override
    public void onClose() {
        if (camera != null) camera.getInputHandler().paused = false;
    }

    public void close() {
        UIManager.get().closeTopGUI();
    }
}
