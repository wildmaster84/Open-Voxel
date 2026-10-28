package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;

/**
 * UMG-style ScrollBox: children are stacked vertically (each keeps its own
 * height, stretched to the viewport width) inside a clipped viewport and
 * scrolled with the mouse wheel. Clipping uses glScissor mapped through the
 * current GL transform, so it works correctly inside a ScaleBox.
 */
public class ScrollBox extends Container {

    private static final float SCROLL_STEP = 28f;
    private static final float BAR_W = 6f;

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
        // The UI batch draws with whatever scissor is active at flush time,
        // so: flush the pre-clip batch, set the clip, draw children (batched),
        // flush again inside the clip, then restore.
        GLUIRenderer.flush();
        org.joml.Matrix4f mv = GLUIRenderer.getModelView();
        // JOML is m<column><row>: translation lives in m30/m31 (NOT m03/m13).
        float m0 = mv.m00(), m1 = mv.m01(), m4 = mv.m10(), m5 = mv.m11();
        float m12 = mv.m30(), m13 = mv.m31();
        float wx0 = m0 * x + m4 * y + m12;
        float wy0 = m1 * x + m5 * y + m13;
        float wx1 = m0 * (x + width) + m4 * (y + height) + m12;
        float wy1 = m1 * (x + width) + m5 * (y + height) + m13;
        int winH = GLUIRenderer.getWindowHeight();
        // glScissor takes PHYSICAL framebuffer pixels; the mapped rect is in
        // window (UI) coordinates. On DPI-scaled displays the framebuffer is
        // bigger than the window, so scale the rect before clipping.
        float sx = GLUIRenderer.getFbScaleX(), sy = GLUIRenderer.getFbScaleY();
        int physH = Math.round(winH * sy);
        // Save any outer clip (nested ScrollBox, PlayerPreview-style passes):
        // an unconditional glDisable afterwards would destroy it. NOTE: int[]
        // glGetIntegerv variant -- the IntBuffer one returns garbage on this
        // JDK/LWJGL combo (see PlayerPreview).
        int[] savedScissor = new int[4];
        net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
        gfx.getScissorBox(savedScissor);
        boolean scissorWas = gfx.isScissorEnabled();
        gfx.setScissor(true, Math.round(wx0 * sx), Math.round(physH - wy1 * sy),
                Math.max(0, Math.round((wx1 - wx0) * sx)), Math.max(0, Math.round((wy1 - wy0) * sy)));
        for (Widget child : children) {
            if (child.isVisible()) child.render();
        }
        GLUIRenderer.flush(); // children draw with the clip active
        if (scissorWas) {
            gfx.setScissor(true, savedScissor[0], savedScissor[1], savedScissor[2], savedScissor[3]);
        } else {
            gfx.setScissor(false, 0, 0, 0, 0);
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
