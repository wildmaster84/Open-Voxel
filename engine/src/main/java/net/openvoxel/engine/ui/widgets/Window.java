package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.UIManager;
import org.lwjgl.glfw.GLFW;

/**
 * Draggable window: a Panel with a title bar. Drag the title bar to move
 * the window (children are canvas-positioned and travel with it, exactly
 * like Panel). Optional close button in the title bar fires onClose.
 *
 * The drag is tracked in update() (widgets only receive click-press
 * events), the same pattern Slider uses.
 */
public class Window extends Panel {

    private final String title;
    private float titleBarHeight = 28f;
    private boolean closable = true;
    private Runnable onClose;
    private boolean dragging;
    private float grabDX, grabDY;
    private float lastMouseX, lastMouseY;

    public Window(float x, float y, float width, float height,
                  String title, float r, float g, float b, float a) {
        super(x, y, width, height, r, g, b, a);
        this.title = title == null ? "" : title;
    }

    public Window withTitleBarHeight(float h) { titleBarHeight = h; return this; }
    public Window withCloseButton(boolean c) { closable = c; return this; }
    public Window onClose(Runnable r) { onClose = r; return this; }

    public float getTitleBarHeight() { return titleBarHeight; }

    @Override
    public boolean onClick(float mouseX, float mouseY, int button) {
        if (button == 0 && mouseY >= y && mouseY <= y + titleBarHeight) {
            // children first: a child overlapping the title bar keeps its click
            boolean childTook = false;
            for (int i = children.size() - 1; i >= 0; i--) {
                Widget c = children.get(i);
                if (c.isVisible() && c.contains(mouseX, mouseY)) {
                    childTook = true;
                    break;
                }
            }
            if (!childTook) {
                if (closable && inCloseButton(mouseX, mouseY)) {
                    if (onClose != null) onClose.run();
                    return true;
                }
                dragging = true;
                grabDX = mouseX - x;
                grabDY = mouseY - y;
                return true;
            }
        }
        return super.onClick(mouseX, mouseY, button);
    }

    @Override
    public void update(float mouseX, float mouseY) {
        super.update(mouseX, mouseY);
        lastMouseX = mouseX;
        lastMouseY = mouseY;
        if (!dragging) return;
        long win = UIManager.get().getWindow();
        if (win != 0 && GLFW.glfwGetMouseButton(win, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS) {
            setBounds(mouseX - grabDX, mouseY - grabDY, width, height);
        } else {
            dragging = false;
        }
    }

    private boolean inCloseButton(float mx, float my) {
        float size = titleBarHeight - 8f;
        if (size < 8f) size = 8f;
        float bx = x + width - size - 6f;
        float by = y + 4f;
        return mx >= bx && mx <= bx + size && my >= by && my <= by + size;
    }

    @Override
    protected void renderWidget() {
        super.renderWidget(); // bg, border, arrange, children
        // chrome drawn over the content area: title bar + close button
        GLUIRenderer.drawPanel(x, y, width, titleBarHeight,
                Theme.SELECTED[0], Theme.SELECTED[1], Theme.SELECTED[2], Theme.SELECTED[3]);
        GLUIRenderer.drawBorder(x, y, width, titleBarHeight, 1f,
                Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]);
        float textScale = 1f;
        float textHeight = GLUIRenderer.getFontHeight() * textScale;
        float ty = y + (titleBarHeight - textHeight) / 2f + textHeight * 0.75f;
        float closeW = closable ? titleBarHeight : 0f;
        float maxW = width - 16f - closeW;
        String t = title;
        while (GLUIRenderer.getTextWidth(t) > maxW && t.length() > 1) {
            t = t.substring(0, t.length() - 1);
        }
        GLUIRenderer.drawText(t, x + 8f, ty,
                Theme.TEXT[0], Theme.TEXT[1], Theme.TEXT[2], Theme.TEXT[3]);
        if (closable) {
            float size = Math.max(8f, titleBarHeight - 8f);
            float bx = x + width - size - 6f;
            float by = y + 4f;
            boolean hov = isHovered() && inCloseButton(lastMouseX, lastMouseY);
            GLUIRenderer.drawPanel(bx, by, size, size,
                    hov ? Theme.RED[0] : Theme.HOVER[0],
                    hov ? Theme.RED[1] : Theme.HOVER[1],
                    hov ? Theme.RED[2] : Theme.HOVER[2],
                    hov ? Theme.RED[3] : Theme.HOVER[3]);
            float cs = size / 28f;
            float ch = GLUIRenderer.getFontHeight() * cs;
            float cy = by + (size - ch) / 2f + ch * 0.75f;
            GLUIRenderer.drawText("x", bx + (size - GLUIRenderer.getTextWidth("x") * cs) / 2f, cy, cs,
                    Theme.TEXT[0], Theme.TEXT[1], Theme.TEXT[2], Theme.TEXT[3]);
        }
    }

}
