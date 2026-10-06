package engine.ui.widgets;

import engine.ui.GLUIRenderer;
import engine.ui.Theme;
import org.lwjgl.glfw.GLFW;


/**
 * Single-line text input. Focused by clicking (Screen manages focus).
 * Receives unicode chars via charTyped() and editing keys via keyPress().
 */
public class TextField extends Widget {
    private String text = "";
    private final String placeholder;
    private int maxLength = 64;
    private boolean focused = false;

    public TextField(float x, float y, float width, float height, String placeholder) {
        super(x, y, width, height);
        this.placeholder = placeholder;
    }

    public String getText() { return text; }
    public void setText(String t) { text = t == null ? "" : t; }
    public void setFocused(boolean f) { focused = f; }
    public TextField maxLength(int n) { maxLength = n; return this; }

    /** Unicode char from GLFW char callback (routed by Screen). */
    public void charTyped(int codepoint) {
        if (!focused) return;
        if (codepoint < 32 || codepoint == 127) return;
        if (text.length() >= maxLength) return;
        text += (char) codepoint;
    }

    /** @return true if the key was consumed (Screen should stop handling it). */
    public boolean keyPress(int key) {
        if (!focused) return false;
        if (key == GLFW.GLFW_KEY_BACKSPACE) {
            if (!text.isEmpty()) text = text.substring(0, text.length() - 1);
            return true;
        }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            focused = false;
            return true;
        }
        return true; // focused field swallows other keys (no hotkeys while typing)
    }

    @Override
    public void onClick(float mouseX, float mouseY, int button) {
        // Focus is assigned by Screen.onMouseClick (click-inside test).
    }

    @Override
    protected void renderWidget() {
        GLUIRenderer.drawPanel(x, y, width, height, Theme.SUNKEN[0], Theme.SUNKEN[1], Theme.SUNKEN[2], Theme.SUNKEN[3]);
        if (focused) {
            GLUIRenderer.drawBorder(x, y, width, height, 2.0f, Theme.BLUE[0], Theme.BLUE[1], Theme.BLUE[2], Theme.BLUE[3]);
        } else {
            GLUIRenderer.drawBorder(x, y, width, height, 2.0f, Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]);
        }

        float fontH = GLUIRenderer.getFontHeight();
        float textY = y + (height - fontH) / 2 + fontH * 0.75f;
        float pad = 8f;
        float innerW = width - pad * 2f - 4f; // room for the caret

        if (text.isEmpty() && !focused) {
            GLUIRenderer.drawText(placeholder, x + pad, textY, Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]);
            return;
        }

        // Tail-scroll: once the text is wider than the field, show the END of
        // it (the caret) — drop leading characters until the rest fits.
        String shown = text;
        int from = 0;
        if (GLUIRenderer.getTextWidth(shown) > innerW) {
            from = shown.length();
            while (from > 0
                    && GLUIRenderer.getTextWidth(shown.substring(from - 1)) <= innerW) {
                from--;
            }
            // from is now the first index whose tail still fits; if the loop
            // never advanced (single huge glyph), show at least the last char.
            if (from > 0) from--; // one extra char of headroom so the cut isn't tight
        }
        GLUIRenderer.drawText(shown.substring(from), x + pad, textY, Theme.TEXT[0], Theme.TEXT[1], Theme.TEXT[2], Theme.TEXT[3]);

        // Blinking caret at end of text while focused.
        if (focused && (System.currentTimeMillis() / 500) % 2 == 0) {
            float caretX = x + pad + GLUIRenderer.getTextWidth(shown.substring(from)) + 2f;
            GLUIRenderer.drawRect(caretX, y + 6f, 2f, height - 12f, 1f, 1f, 1f, 1f);
        }
    }
}
