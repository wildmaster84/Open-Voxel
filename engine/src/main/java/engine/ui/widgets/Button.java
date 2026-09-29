package engine.ui.widgets;

import engine.ui.GLUIRenderer;
import engine.ui.Theme;

import java.util.function.Consumer;

/** Clickable button with hover highlight and a click callback. */
public class Button extends Widget {
    private String text;
    private Consumer<Button> onClick;

    private float bgR = Theme.PANEL[0], bgG = Theme.PANEL[1], bgB = Theme.PANEL[2], bgA = Theme.PANEL[3];
    private float hoverR = Theme.HOVER[0], hoverG = Theme.HOVER[1], hoverB = Theme.HOVER[2], hoverA = Theme.HOVER[3];

    public Button(float x, float y, float width, float height, String text, Consumer<Button> onClick) {
        super(x, y, width, height);
        this.text = text;
        this.onClick = onClick;
    }

    public Button bg(float r, float g, float b, float a) {
        this.bgR = r; this.bgG = g; this.bgB = b; this.bgA = a;
        return this;
    }

    public Button hover(float r, float g, float b, float a) {
        this.hoverR = r; this.hoverG = g; this.hoverB = b; this.hoverA = a;
        return this;
    }

    public void setText(String text) { this.text = text; }

    @Override
    protected void renderWidget() {
        float r = hovered ? hoverR : bgR;
        float g = hovered ? hoverG : bgG;
        float b = hovered ? hoverB : bgB;
        float a = hovered ? hoverA : bgA;

        GLUIRenderer.drawPanel(x, y, width, height, r, g, b, a);
        // Border: blue accent on hover, panel border otherwise (launcher style).
        float[] bc = hovered ? Theme.BLUE : Theme.BORDER;
        GLUIRenderer.drawBorder(x, y, width, height, 2.0f, bc[0], bc[1], bc[2], bc[3]);

        float textWidth = GLUIRenderer.getTextWidth(text);
        float textHeight = GLUIRenderer.getFontHeight();
        float textX = x + (width - textWidth) / 2;
        float textY = y + (height - textHeight) / 2 + textHeight * 0.75f;
        GLUIRenderer.drawText(text, textX, textY, Theme.TEXT[0], Theme.TEXT[1], Theme.TEXT[2], Theme.TEXT[3]);
    }

    @Override
    public void onClick(float mouseX, float mouseY, int button) {
        if (button == 0 && onClick != null) onClick.accept(this);
    }
}
