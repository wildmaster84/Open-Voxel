package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.UIManager;

import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

public abstract class Screen extends net.openvoxel.engine.gui.GUI
        implements net.openvoxel.engine.ui.WidgetHost {
    protected final Camera camera;
    protected int windowWidth;
    protected int windowHeight;

    private final List<Widget> widgets = new ArrayList<>();

    protected Screen(Camera camera) {
        this.camera = camera;
        int[] s = currentSize();
        this.windowWidth = s[0];
        this.windowHeight = s[1];
    }

    protected Screen(int width, int height) {
        this.camera = null;
        this.windowWidth = width;
        this.windowHeight = height;
    }

    private int[] currentSize() {
        int[] w = new int[1], h = new int[1];
        GLFW.glfwGetWindowSize(UIManager.get().getWindow(), w, h);
        return new int[]{w[0], h[0]};
    }

    protected <T extends Widget> T add(T widget) {
        widgets.add(widget);
        return widget;
    }

    public <T extends Widget> java.util.List<T> widgetsOf(Class<T> type) {
        java.util.List<T> out = new java.util.ArrayList<>();
        for (Widget w : widgets) w.collectOf(type, out);
        return out;
    }

    @Override
    public void setOutsideClickHook(java.util.function.IntConsumer hook) {
        outsideClickHook = hook;
    }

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
            built = false;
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
        java.util.List<TextField> fields = new java.util.ArrayList<>();
        for (Widget w : widgets) w.collectTextFields(fields);
        for (TextField tf : fields) {
            tf.setFocused(false);
        }
        for (int i = widgets.size() - 1; i >= 0; i--) {
            Widget w = widgets.get(i);
            if (w.isVisible() && w.contains(x, y) && w.onClick(x, y, button)) {
                return;
            }
        }

        java.util.function.IntConsumer hook = outsideClickHook;

        if (hook != null) {
            boolean inside = false;
            for (Widget w : widgets) {
                if (w.isVisible() && w.contentContains(x, y)) { inside = true; break; }
            }
            if (!inside) hook.accept(button);
        }
    }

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
