package net.openvoxel.builder;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.widgets.Widget;

/**
 * Builder-styled button: flat toolbar text button, small boxed tool button,
 * or accent primary. Replaces the engine Button in the editor chrome so the
 * whole window shares one look (hover fill, accent hint, no boxed clutter).
 */
class UiButton extends Widget {

    /** Text button; fills on hover. */
    static final int FLAT = 0;
    /** Small boxed tool button (align / z-order strip). */
    static final int TOOL = 1;
    /** Accent-filled primary action. */
    static final int PRIMARY = 2;
    /** Flat button with accent text (export actions). */
    static final int ACCENT = 3;

    private String label;
    private final Runnable action;
    private final int style;
    private boolean active;
    private float textScale = 1f;
    private boolean leftText;
    private float padLeft = 12f;

    UiButton(float x, float y, float w, float h, String label, int style, Runnable action) {
        super(x, y, w, h);
        this.label = label;
        this.style = style;
        this.action = action;
    }

    UiButton active(boolean a) { this.active = a; return this; }
    UiButton scale(float s) { this.textScale = s; return this; }
    /** Left-align the label with padding (list rows) instead of centering. */
    UiButton left(float pad) { this.leftText = true; this.padLeft = pad; return this; }
    void setActive(boolean a) { this.active = a; }
    void setLabel(String s) { this.label = s; }

    /** Width a FLAT/ACCENT button needs for its label. */
    static float flatWidth(String label) {
        return GLUIRenderer.getTextWidth(label) + 22f;
    }

    @Override
    protected void renderWidget() {
        float[] bg = null, fg, bd = null;
        switch (style) {
            case PRIMARY:
                bg = hovered ? BuilderUi.OK : BuilderUi.OK_DEEP;
                fg = BuilderUi.DARK;
                break;
            case ACCENT:
                if (hovered) { bg = BuilderUi.HOVER; bd = BuilderUi.BORDER; }
                fg = hovered ? BuilderUi.ACCENT : BuilderUi.ACCENT;
                break;
            case TOOL:
                bg = active ? BuilderUi.SELECTED : (hovered ? BuilderUi.HOVER : BuilderUi.CARD);
                bd = (active || hovered) ? BuilderUi.ACCENT : BuilderUi.BORDER;
                fg = (active || hovered) ? BuilderUi.TEXT : BuilderUi.DIM;
                break;
            default: // FLAT
                if (hovered) { bg = BuilderUi.HOVER; bd = BuilderUi.BORDER; }
                fg = BuilderUi.TEXT;
        }
        if (bg != null) {
            GLUIRenderer.drawPanel(x, y, width, height, bg[0], bg[1], bg[2], bg[3]);
        }
        if (bd != null) {
            GLUIRenderer.drawBorder(x, y, width, height, 1f, bd[0], bd[1], bd[2], bd[3]);
        }
        float tw = GLUIRenderer.getTextWidth(label) * textScale;
        float th = GLUIRenderer.getFontHeight() * textScale;
        float tx = leftText ? x + padLeft : x + (width - tw) / 2f;
        float ty = y + (height - th) / 2f + th * 0.75f;
        GLUIRenderer.drawText(label, tx, ty, textScale, fg[0], fg[1], fg[2], fg[3]);
    }

    @Override
    public boolean onClick(float mouseX, float mouseY, int button) {
        if (button == 0 && action != null) {
            action.run();
            return true;
        }
        return false;
    }
}
