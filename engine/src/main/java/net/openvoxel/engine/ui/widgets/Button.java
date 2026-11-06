package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;

import java.util.function.Consumer;

/** Clickable button with hover highlight and a click callback. */
public class Button extends Widget {
    private String text;
    private Consumer<Button> onClick;

    private float bgR = Theme.PANEL[0], bgG = Theme.PANEL[1], bgB = Theme.PANEL[2], bgA = Theme.PANEL[3];
    private float hoverR = Theme.HOVER[0], hoverG = Theme.HOVER[1], hoverB = Theme.HOVER[2], hoverA = Theme.HOVER[3];
    private float textScale = 1f;
    private float tr = Theme.TEXT[0], tg = Theme.TEXT[1], tb = Theme.TEXT[2], ta = Theme.TEXT[3];

    public Button(float x, float y, float width, float height, String text, Consumer<Button> onClick) {
        super(x, y, width, height);
        this.text = text;
        this.onClick = onClick;
    }

    public void setText(String text) { this.text = text; }

    public Button textScale(float s) { this.textScale = s; return this; }

    /** Overrides the label color (theme default otherwise). */
    public Button textColor(float r, float g, float b, float a) {
        this.tr = r; this.tg = g; this.tb = b; this.ta = a;
        return this;
    }

    /** Override the theme default colors (launcher style) with custom ones. */
    public Button colors(float br, float bg, float bb, float ba,
                         float hr, float hg, float hb, float ha) {
        bgR = br; bgG = bg; bgB = bb; bgA = ba;
        hoverR = hr; hoverG = hg; hoverB = hb; hoverA = ha;
        return this;
    }

    @Override
    protected void renderWidget() {
        float r = hovered ? hoverR : bgR;
        float g = hovered ? hoverG : bgG;
        float b = hovered ? hoverB : bgB;
        float a = hovered ? hoverA : bgA;

        GLUIRenderer.drawPanel(x, y, width, height, r, g, b, a);
        // Border: blue accent on hover, panel border otherwise (launcher style).
        float[] bc = hovered ? Theme.BLUE : Theme.BORDER;
        GLUIRenderer.drawBorder(x, y, width, height, 1f, bc[0], bc[1], bc[2], bc[3]);

        float textWidth = GLUIRenderer.getTextWidth(text) * textScale;
        float textHeight = GLUIRenderer.getFontHeight() * textScale;
        float textX = x + (width - textWidth) / 2;
        float textY = y + (height - textHeight) / 2 + textHeight * 0.75f;
        GLUIRenderer.drawText(text, textX, textY, textScale,
                tr, tg, tb, ta);
    }

    @Override
    public boolean onClick(float mouseX, float mouseY, int button) {
        if (button == 0 && onClick != null) {
            net.openvoxel.engine.audio.SoundEngine.playGlobal("ui.click");
            onClick.accept(this);
            return true;
        }
        return false;
    }
}
