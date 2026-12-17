package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import org.lwjgl.glfw.GLFW;

public class TextField extends Widget {
    private String text = "";
    private int cursor;
    private final String placeholder;
    private int maxLength = 64;
    private boolean focused = false;

    public TextField(float x, float y, float width, float height, String placeholder) {
        super(x, y, width, height);
        this.placeholder = placeholder;
    }

    public String getText() { return text; }
    public void setText(String t) { text = t == null ? "" : t; cursor = text.length(); }
    public void setFocused(boolean f) { focused = f; }
    public TextField maxLength(int n) { maxLength = n; return this; }
    public int getCursor() { return cursor; }

    public void charTyped(int codepoint) {
        if (!focused) return;
        if (codepoint < 32 || codepoint == 127) return;
        if (text.length() >= maxLength) return;
        text = text.substring(0, cursor) + (char) codepoint + text.substring(cursor);
        cursor++;
    }

    private static boolean ctrlDown() {
        long win = net.openvoxel.engine.ui.UIManager.get().getWindow();
        return win != 0 && (GLFW.glfwGetKey(win, GLFW.GLFW_KEY_LEFT_CONTROL) == GLFW.GLFW_PRESS
                || GLFW.glfwGetKey(win, GLFW.GLFW_KEY_RIGHT_CONTROL) == GLFW.GLFW_PRESS);
    }

    private void paste() {
        long win = net.openvoxel.engine.ui.UIManager.get().getWindow();
        if (win == 0) return;
        String clip = GLFW.glfwGetClipboardString(win);
        if (clip == null) return;
        for (int i = 0; i < clip.length() && text.length() < maxLength; i++) {
            char c = clip.charAt(i);
            if (c < 32 || c == 127) continue;
            text += c;
        }
    }

    public boolean keyPress(int key) {
        if (!focused) return false;
        if (key == GLFW.GLFW_KEY_V && ctrlDown()) {
            paste();
            return true;
        }
        if (key == GLFW.GLFW_KEY_BACKSPACE) {
            if (cursor > 0) {
                text = text.substring(0, cursor - 1) + text.substring(cursor);
                cursor--;
            }
            return true;
        }
        if (key == GLFW.GLFW_KEY_DELETE) {
            if (cursor < text.length()) text = text.substring(0, cursor) + text.substring(cursor + 1);
            return true;
        }
        if (key == GLFW.GLFW_KEY_LEFT) {
            cursor = Math.max(0, cursor - 1);
            return true;
        }
        if (key == GLFW.GLFW_KEY_RIGHT) {
            cursor = Math.min(text.length(), cursor + 1);
            return true;
        }
        if (key == GLFW.GLFW_KEY_HOME) {
            cursor = 0;
            return true;
        }
        if (key == GLFW.GLFW_KEY_END) {
            cursor = text.length();
            return true;
        }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            return false;
        }
        return true;
    }

    @Override
    public boolean onClick(float mouseX, float mouseY, int button) {
        if (contains(mouseX, mouseY)) { setFocused(true); return true; }
        return false;
    }

    @Override
    protected void renderWidget() {
        GLUIRenderer.drawPanel(x, y, width, height, Theme.SUNKEN[0], Theme.SUNKEN[1], Theme.SUNKEN[2], Theme.SUNKEN[3]);
        if (focused) {
        GLUIRenderer.drawBorder(x, y, width, height, 1f, Theme.BLUE[0], Theme.BLUE[1], Theme.BLUE[2], Theme.BLUE[3]);
        } else {
        GLUIRenderer.drawBorder(x, y, width, height, 1f, Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]);
        }

        float fontH = GLUIRenderer.getFontHeight();
        float textY = y + (height - fontH) / 2 + fontH * 0.75f;
        float pad = 8f;
        float innerW = width - pad * 2f - 4f;

        if (text.isEmpty() && !focused) {
            GLUIRenderer.drawText(placeholder, x + pad, textY, Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]);
            return;
        }

        String shown = text;
        int from = 0, to = shown.length();
        if (GLUIRenderer.getTextWidth(shown) > innerW) {
            from = Math.min(cursor, shown.length());
            to = from;
            while (from > 0
                    && GLUIRenderer.getTextWidth(shown.substring(from - 1, to)) <= innerW) {
                from--;
            }
            while (to < shown.length()
                    && GLUIRenderer.getTextWidth(shown.substring(from, to + 1)) <= innerW) {
                to++;
            }
        }
        GLUIRenderer.drawText(shown.substring(from, to), x + pad, textY, Theme.TEXT[0], Theme.TEXT[1], Theme.TEXT[2], Theme.TEXT[3]);

        if (focused && (System.currentTimeMillis() / 500) % 2 == 0) {
            float caretX = x + pad + GLUIRenderer.getTextWidth(shown.substring(from, Math.min(cursor, to))) + 2f;
            GLUIRenderer.drawRect(caretX, y + 6f, 2f, height - 12f, 1f, 1f, 1f, 1f);
        }
    }
}
