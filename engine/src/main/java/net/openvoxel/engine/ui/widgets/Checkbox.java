package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;

import java.util.function.Consumer;

/** Labeled toggle box. Box size = widget height; label to the right. */
public class Checkbox extends Widget {

    private String text;
    private boolean checked;
    private Consumer<Boolean> onChange;

    public Checkbox(float x, float y, float width, float height, String text,
                    boolean checked, Consumer<Boolean> onChange) {
        super(x, y, width, height);
        this.text = text;
        this.checked = checked;
        this.onChange = onChange;
    }

    public boolean isChecked() { return checked; }
    public void setChecked(boolean c) { checked = c; }
    public void setText(String t) { text = t; }

    @Override
    public boolean onClick(float mouseX, float mouseY, int button) {
        if (button != 0) return false;
        checked = !checked;
        if (onChange != null) onChange.accept(checked);
        return true;
    }

    @Override
    protected void renderWidget() {
        float box = height;
        float[] bg = hovered ? Theme.HOVER : Theme.SUNKEN;
        GLUIRenderer.drawPanel(x, y, box, box, bg[0], bg[1], bg[2], bg[3]);
        float[] bc = hovered ? Theme.BLUE : Theme.BORDER;
        GLUIRenderer.drawBorder(x, y, box, box, 1f, bc[0], bc[1], bc[2], bc[3]);
        if (checked) {
            float inset = Math.max(3f, box * 0.22f);
            float[] f = Theme.BLUE;
            GLUIRenderer.drawPanel(x + inset, y + inset, box - inset * 2, box - inset * 2,
                    f[0], f[1], f[2], f[3]);
        }
        if (text != null && !text.isEmpty()) {
            float ty = y + (height - GLUIRenderer.getFontHeight()) / 2f + GLUIRenderer.getFontHeight() * 0.75f;
            float[] t = Theme.TEXT;
            GLUIRenderer.drawText(text, x + box + 8, ty, t[0], t[1], t[2], t[3]);
        }
    }
}
