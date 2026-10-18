package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.ui.GLUIRenderer;

/** Minecraft-style 5-bar connection quality indicator.
 *  level = number of lit bars (0-5); unlit bars render dark. */
public class PingBars extends Widget {

    private int level = 5;
    private float r = 0.2f, g = 0.8f, b = 0.2f;

    public PingBars(float x, float y) {
        super(x, y, 24, 15);
    }

    public PingBars level(int l) { this.level = Math.max(0, Math.min(5, l)); return this; }
    public PingBars color(float r, float g, float b) { this.r = r; this.g = g; this.b = b; return this; }

    @Override
    protected void renderWidget() {
        for (int i = 0; i < 5; i++) {
            float bh = 3 + i * 2.5f;
            float barX = x + i * 5;
            float barY = y + height - bh;
            if (i < level) {
                GLUIRenderer.drawRect(barX, barY, 4, bh, r, g, b, 1f);
            } else {
                GLUIRenderer.drawRect(barX, barY, 4, bh, 0.15f, 0.15f, 0.15f, 1f);
            }
        }
    }
}
