package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import org.lwjgl.opengl.GL11;

/**
 * UMG-style ScrollBox: children are stacked vertically (each keeps its own
 * height, stretched to the viewport width) inside a clipped viewport and
 * scrolled with the mouse wheel. Clipping uses glScissor mapped through the
 * current GL transform, so it works correctly inside a ScaleBox.
 */
public class ScrollBox extends Container {

    private static final float SCROLL_STEP = 28f;
    private static final float BAR_W = 6f;
    private static final java.nio.FloatBuffer MV = org.lwjgl.BufferUtils.createFloatBuffer(16);

    private float spacing;
    private float scrollOffset;
    private float contentHeight;

    public ScrollBox(float x, float y, float width, float height) {
        super(x, y, width, height);
    }

    public ScrollBox spacing(float s) { this.spacing = s; return this; }
    public float getScrollOffset() { return scrollOffset; }
    public float getContentHeight() { return contentHeight; }

    public void scrollTo(float offset) {
        // arrange() clamps against contentHeight once layout has run
        scrollOffset = offset;
    }

    private float maxScroll() { return Math.max(0, contentHeight - height); }

    @Override
    protected void arrange() {
        float total = 0;
        for (Widget child : children) total += child.getHeight() + spacing;
        if (!children.isEmpty()) total -= spacing;
        contentHeight = total;
        scrollOffset = Math.max(0, Math.min(scrollOffset, maxScroll()));

        float childW = width - (contentHeight > height ? BAR_W + 4 : 0);
        float cy = y - scrollOffset;
        for (Widget child : children) {
            // 1px inset: keeps child borders off the scissor clip lines
            // (the spacing gap absorbs the vertical shift)
            child.setBounds(x + 1, cy + 1, childW - 2, child.getHeight());
            cy += child.getHeight() + spacing;
        }
    }

    @Override
    protected void renderWidget() {
        arrange();

        // Clip the viewport in true window coords: glScissor ignores the
        // modelview, so map the rect through the current transform (ScaleBox).
        MV.clear();
        GL11.glGetFloatv(GL11.GL_MODELVIEW_MATRIX, MV);
        float m0 = MV.get(0), m1 = MV.get(1), m4 = MV.get(4), m5 = MV.get(5);
        float m12 = MV.get(12), m13 = MV.get(13);
        float wx0 = m0 * x + m4 * y + m12;
        float wy0 = m1 * x + m5 * y + m13;
        float wx1 = m0 * (x + width) + m4 * (y + height) + m12;
        float wy1 = m1 * (x + width) + m5 * (y + height) + m13;
        int winH = GLUIRenderer.getWindowHeight();
        // Save any outer clip (nested ScrollBox, PlayerPreview-style passes):
        // an unconditional glDisable afterwards would destroy it. NOTE: int[]
        // glGetIntegerv variant -- the IntBuffer one returns garbage on this
        // JDK/LWJGL combo (see PlayerPreview).
        int[] savedScissor = new int[4];
        GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, savedScissor);
        boolean scissorWas = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        GL11.glScissor(Math.round(wx0), Math.round(winH - wy1),
                Math.max(0, Math.round(wx1 - wx0)), Math.max(0, Math.round(wy1 - wy0)));
        for (Widget child : children) {
            if (child.isVisible()) child.render();
        }
        if (scissorWas) {
            GL11.glScissor(savedScissor[0], savedScissor[1], savedScissor[2], savedScissor[3]);
        } else {
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
        }

        // Scrollbar, drawn unclipped in design space (the active GL transform
        // scales it along with everything else).
        if (contentHeight > height) {
            float trackX = x + width - BAR_W;
            float[] bc = Theme.BORDER;
            GLUIRenderer.drawPanel(trackX, y, BAR_W, height, bc[0], bc[1], bc[2], 0.4f);
            float thumbH = Math.max(16, height * height / contentHeight);
            float thumbY = y + (maxScroll() == 0 ? 0 : (scrollOffset / maxScroll()) * (height - thumbH));
            float[] hc = Theme.HOVER;
            GLUIRenderer.drawPanel(trackX, thumbY, BAR_W, thumbH, hc[0], hc[1], hc[2], 0.9f);
        }
    }

    @Override
    public boolean onScroll(float mouseX, float mouseY, double dy) {
        if (!isVisible() || !contains(mouseX, mouseY)) return false;
        arrange(); // fresh contentHeight before clamping
        scrollTo(scrollOffset - (float) dy * SCROLL_STEP);
        return true;
    }
}
