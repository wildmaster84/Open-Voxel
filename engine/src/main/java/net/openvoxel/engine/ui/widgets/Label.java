package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;

/** Text label with alignment. */
public class Label extends Widget {
    public static final int ALIGN_LEFT = 0, ALIGN_CENTER = 1, ALIGN_RIGHT = 2;

    private String text;
    private float r = Theme.TEXT[0], g = Theme.TEXT[1], b = Theme.TEXT[2], a = Theme.TEXT[3];
    private boolean center;
    private float textScale = 1f;
    private int align = ALIGN_LEFT;

    public Label(float x, float y, String text) {
        super(x, y, 0, GLUIRenderer.getFontHeight());
        this.text = text;
    }

    public Label center(float containerWidth) {
        this.center = true;
        this.width = containerWidth;
        return this;
    }

    public Label color(float r, float g, float b, float a) {
        this.r = r; this.g = g; this.b = b; this.a = a;
        return this;
    }

    public Label textScale(float s) { this.textScale = s; return this; }

    /** Horizontal alignment within the label's own width (right-aligned
     *  text grows LEFT from the right edge -- it can never overflow right). */
    public Label align(int a) { this.align = a; return this; }

    public void setText(String text) { this.text = text; }

    @Override
    protected void renderWidget() {
        if (text == null) return;
        float tw = GLUIRenderer.getTextWidth(text) * textScale;
        float textX;
        if (center || align == ALIGN_CENTER) {
            textX = x + (width - tw) / 2;
        } else if (align == ALIGN_RIGHT) {
            textX = x + width - tw;
        } else {
            textX = x;
        }
        GLUIRenderer.drawText(text, textX, y, textScale, r, g, b, a);
    }
}
