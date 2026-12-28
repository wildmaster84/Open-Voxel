package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;

public class ScrollBox extends Container {

    private static final float SCROLL_STEP = 28f;
    private static final float BAR_GAP = 4f;

    private float spacing;
    private float scrollOffset;
    private float contentHeight;
    private float barWidth = 6f;
    private float thumbMin = 16f;
    private float[] barColor;
    private float[] thumbColor;

    public ScrollBox(float x, float y, float width, float height) {
        super(x, y, width, height);
    }

    public ScrollBox spacing(float s) { this.spacing = s; return this; }
    public ScrollBox barWidth(float w) { this.barWidth = Math.max(1f, w); return this; }
    public ScrollBox barMinThumb(float h) { this.thumbMin = Math.max(1f, h); return this; }
    public ScrollBox barColor(float r, float g, float b, float a) {
        this.barColor = new float[]{r, g, b, a};
        return this;
    }
    public ScrollBox thumbColor(float r, float g, float b, float a) {
        this.thumbColor = new float[]{r, g, b, a};
        return this;
    }
    public float getScrollOffset() { return scrollOffset; }
    public float getContentHeight() { return contentHeight; }

    public void scrollTo(float offset) {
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

        float childW = width - (contentHeight > height ? barWidth + BAR_GAP : 0);
        float cy = y - scrollOffset;
        for (Widget child : children) {
            child.setBounds(x + 1, cy + 1, childW - 2, child.getHeight());
            cy += child.getHeight() + spacing;
        }
    }

    @Override
    protected void renderWidget() {
        arrange();

        GLUIRenderer.flush();
        org.joml.Matrix4f mv = GLUIRenderer.getModelView();
        float m0 = mv.m00(), m1 = mv.m01(), m4 = mv.m10(), m5 = mv.m11();
        float m12 = mv.m30(), m13 = mv.m31();
        float wx0 = m0 * x + m4 * y + m12;
        float wy0 = m1 * x + m5 * y + m13;
        float wx1 = m0 * (x + width) + m4 * (y + height) + m12;
        float wy1 = m1 * (x + width) + m5 * (y + height) + m13;
        int winH = GLUIRenderer.getWindowHeight();
        float sx = GLUIRenderer.getFbScaleX(), sy = GLUIRenderer.getFbScaleY();
        int physH = Math.round(winH * sy);
        int[] savedScissor = new int[4];
        net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
        gfx.getScissorBox(savedScissor);
        boolean scissorWas = gfx.isScissorEnabled();
        gfx.setScissor(true, Math.round(wx0 * sx), Math.round(physH - wy1 * sy),
                Math.max(0, Math.round((wx1 - wx0) * sx)), Math.max(0, Math.round((wy1 - wy0) * sy)));
        for (Widget child : children) {
            if (child.isVisible()) child.render();
        }
        GLUIRenderer.flush();
        if (scissorWas) {
            gfx.setScissor(true, savedScissor[0], savedScissor[1], savedScissor[2], savedScissor[3]);
        } else {
            gfx.setScissor(false, 0, 0, 0, 0);
        }

        if (contentHeight > height) {
            float trackX = x + width - barWidth;
            float[] bc = barColor != null ? barColor : Theme.BORDER;
            float ba = barColor != null ? barColor[3] : 0.4f;
            GLUIRenderer.drawPanel(trackX, y, barWidth, height, bc[0], bc[1], bc[2], ba);
            float thumbH = Math.max(thumbMin, height * height / contentHeight);
            float thumbY = y + (maxScroll() == 0 ? 0 : (scrollOffset / maxScroll()) * (height - thumbH));
            float[] hc = thumbColor != null ? thumbColor : Theme.HOVER;
            float ha = thumbColor != null ? thumbColor[3] : 0.9f;
            GLUIRenderer.drawPanel(trackX, thumbY, barWidth, thumbH, hc[0], hc[1], hc[2], ha);
        }
    }

    @Override
    public boolean onScroll(float mouseX, float mouseY, double dy) {
        if (!isVisible() || !contains(mouseX, mouseY)) return false;
        arrange();
        scrollTo(scrollOffset - (float) dy * SCROLL_STEP);
        return true;
    }
}
