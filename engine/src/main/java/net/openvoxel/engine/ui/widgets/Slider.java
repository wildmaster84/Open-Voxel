package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.UIManager;
import org.lwjgl.glfw.GLFW;

import java.util.function.Consumer;

/**
 * Horizontal value slider. Click jumps, drag scrubs (tracked in update()
 * since widgets only receive click-press events).
 */
public class Slider extends Widget {

    private float min, max, value;
    private Consumer<Float> onChange;
    private boolean dragging;

    public Slider(float x, float y, float width, float height,
                  float min, float max, float value, Consumer<Float> onChange) {
        super(x, y, width, height);
        this.min = min;
        this.max = max;
        this.value = clamp(value);
        this.onChange = onChange;
    }

    public float getValue() { return value; }
    public void setValue(float v) { value = clamp(v); }

    private float clamp(float v) {
        return Math.max(min, Math.min(max, v));
    }

    @Override
    public boolean onClick(float mouseX, float mouseY, int button) {
        if (button != 0) return false;
        dragging = true;
        scrubTo(mouseX);
        return true;
    }

    @Override
    public void update(float mouseX, float mouseY) {
        super.update(mouseX, mouseY);
        if (!dragging) return;
        long win = UIManager.get().getWindow();
        if (win != 0 && GLFW.glfwGetMouseButton(win, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS) {
            scrubTo(mouseX);
        } else {
            dragging = false;
        }
    }

    private void scrubTo(float mouseX) {
        float frac = width > 0 ? (mouseX - x) / width : 0f;
        float v = clamp(min + frac * (max - min));
        if (v != value) {
            value = v;
            if (onChange != null) onChange.accept(value);
        }
    }

    @Override
    protected void renderWidget() {
        float trackH = Math.min(8f, height * 0.4f);
        float ty = y + (height - trackH) / 2f;
        float[] s = Theme.SUNKEN;
        GLUIRenderer.drawPanel(x, ty, width, trackH, s[0], s[1], s[2], s[3]);

        float range = max - min;
        float frac = range > 0 ? (value - min) / range : 0f;
        float fillW = frac * width;
        float[] b = Theme.BLUE;
        GLUIRenderer.drawPanel(x, ty, fillW, trackH, b[0], b[1], b[2], b[3]);

        float[] bc = hovered || dragging ? Theme.BLUE : Theme.BORDER;
        GLUIRenderer.drawBorder(x, ty, width, trackH, 1f, bc[0], bc[1], bc[2], bc[3]);

        float knobW = Math.min(10f, height * 0.5f);
        float kx = x + fillW - knobW / 2f;
        float[] t = Theme.TEXT;
        GLUIRenderer.drawPanel(kx, y, knobW, height, t[0], t[1], t[2], t[3]);
    }
}
