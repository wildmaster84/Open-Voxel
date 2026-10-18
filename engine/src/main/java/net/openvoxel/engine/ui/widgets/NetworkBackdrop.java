package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;

import java.util.Random;

/**
 * "Network" backdrop for the server list: drifting voxel nodes linked by
 * lines to their neighbors, with random nodes firing a glow pulse that
 * brightens the edges around them - like a living network map.
 * Add FIRST in build() so real widgets keep click priority.
 */
public class NetworkBackdrop extends Widget {

    private static final int NODE_COUNT = 26;
    private static final float LINK_DIST = 230f;     // px; nodes closer than this get a line
    private static final float PULSE_TIME = 1.6f;    // seconds per glow pulse

    // Node accent colors: water blue / grass green / purple (homepage set).
    private static final float[][] COLORS = {
        {0.306f, 0.788f, 0.961f},  // blue
        {0.427f, 0.749f, 0.345f},  // green
        {0.541f, 0.427f, 0.749f},  // purple
        {0.306f, 0.788f, 0.961f},  // blue (weighted)
    };

    private final float[] px = new float[NODE_COUNT];
    private final float[] py = new float[NODE_COUNT];
    private final float[] vx = new float[NODE_COUNT];
    private final float[] vy = new float[NODE_COUNT];
    private final float[] size = new float[NODE_COUNT];
    private final float[] pulseAt = new float[NODE_COUNT];  // pulse start time (s), -1 idle
    private final int[] colorIdx = new int[NODE_COUNT];

    private boolean seeded = false;
    private float time = 0f;
    private long lastNanos = 0;
    private Random rng;

    public NetworkBackdrop(float x, float y, float w, float h) {
        super(x, y, w, h);
    }

    private void seed() {
        rng = new Random();
        for (int i = 0; i < NODE_COUNT; i++) {
            px[i] = rng.nextFloat();
            py[i] = rng.nextFloat();
            double ang = rng.nextDouble() * Math.PI * 2;
            float sp = 10f + rng.nextFloat() * 18f;   // px/s drift
            vx[i] = (float) Math.cos(ang) * sp;
            vy[i] = (float) Math.sin(ang) * sp;
            size[i] = 10f + rng.nextFloat() * 10f;
            pulseAt[i] = -1f;
            colorIdx[i] = rng.nextInt(COLORS.length);
        }
        seeded = true;
        lastNanos = System.nanoTime();
    }

    private static float clamp(float v) { return v > 1f ? 1f : Math.max(v, 0f); }

    /** Mini isometric voxel cube, like the launcher banner's. */
    private void drawCube(float cx, float cy, float s, float[] base, float alpha, float glow) {
        float hw = s / 2f, hh = s / 4f, bh = s / 2f;
        float ty = cy - bh / 2f;
        float boost = 1f + glow * 0.8f;

        GLUIRenderer.drawQuad(cx, ty - hh, cx + hw, ty, cx, ty + hh, cx - hw, ty,
                clamp(base[0] * 1.3f * boost), clamp(base[1] * 1.3f * boost), clamp(base[2] * 1.3f * boost), alpha);
        GLUIRenderer.drawQuad(cx - hw, ty, cx, ty + hh, cx, ty + hh + bh, cx - hw, ty + bh,
                clamp(base[0] * 0.7f * boost), clamp(base[1] * 0.7f * boost), clamp(base[2] * 0.7f * boost), alpha);
        GLUIRenderer.drawQuad(cx + hw, ty, cx, ty + hh, cx, ty + hh + bh, cx + hw, ty + bh,
                clamp(base[0] * 0.95f * boost), clamp(base[1] * 0.95f * boost), clamp(base[2] * 0.95f * boost), alpha);
    }

    /** Glow halo: expanding translucent squares around a pulsing node. */
    private void drawHalo(float cx, float cy, float s, float[] c, float intensity) {
        for (int ring = 1; ring <= 3; ring++) {
            float r = s * (0.9f + ring * 0.7f + (1f - intensity) * 0.5f);
            float a = intensity * 0.10f / ring;
            GLUIRenderer.drawPanel(cx - r, cy - r, r * 2, r * 2, c[0], c[1], c[2], a);
        }
    }

    /** Current glow intensity of node i: smooth up-down pulse, 0 when idle. */
    private float glowOf(int i) {
        if (pulseAt[i] < 0f) return 0f;
        float t = (time - pulseAt[i]) / PULSE_TIME;
        if (t >= 1f) { pulseAt[i] = -1f; return 0f; }
        return (float) Math.sin(t * Math.PI);
    }

    @Override
    protected void renderWidget() {
        if (!seeded) seed();
        long now = System.nanoTime();
        float dt = (now - lastNanos) / 1_000_000_000f;
        if (dt > 0.1f) dt = 0.1f;
        lastNanos = now;
        time += dt;

        // Same navy aurora base as the menu backdrop.
        float hh = height / 2f;
        GLUIRenderer.drawGradientV(x, y, width, hh,
                Theme.BG[0], Theme.BG[1], Theme.BG[2], 1f,
                0.051f, 0.071f, 0.125f, 1f);
        GLUIRenderer.drawGradientV(x, y + hh, width, height - hh,
                0.051f, 0.071f, 0.125f, 1f,
                0.039f, 0.059f, 0.094f, 1f);

        // Advance + wrap nodes; randomly ignite pulses.
        for (int i = 0; i < NODE_COUNT; i++) {
            float nx = px[i] + vx[i] * dt / width;
            float ny = py[i] + vy[i] * dt / height;
            if (nx < -0.04f) nx = 1.04f; else if (nx > 1.04f) nx = -0.04f;
            if (ny < -0.04f) ny = 1.04f; else if (ny > 1.04f) ny = -0.04f;
            px[i] = nx; py[i] = ny;
            if (pulseAt[i] < 0f && rng.nextFloat() < dt * 0.35f) pulseAt[i] = time;
        }

        float[] ax = new float[NODE_COUNT], ay = new float[NODE_COUNT], glow = new float[NODE_COUNT];
        for (int i = 0; i < NODE_COUNT; i++) {
            ax[i] = x + px[i] * width;
            ay[i] = y + py[i] * height;
            glow[i] = glowOf(i);
        }

        // Links: distance-faded lines; endpoints' glow brightens the link.
        for (int i = 0; i < NODE_COUNT; i++) {
            for (int j = i + 1; j < NODE_COUNT; j++) {
                float dx = ax[i] - ax[j], dy = ay[i] - ay[j];
                float d = (float) Math.sqrt(dx * dx + dy * dy);
                if (d > LINK_DIST) continue;
                float fade = 1f - d / LINK_DIST;
                float a = fade * 0.16f + glow[i] * fade * 0.35f + glow[j] * fade * 0.35f;
                if (a < 0.01f) continue;
                GLUIRenderer.drawLine(ax[i], ay[i], ax[j], ay[j], 1.5f,
                        Theme.BLUE[0], Theme.BLUE[1], Theme.BLUE[2], Math.min(a, 0.8f));
            }
        }

        // Nodes + halos.
        for (int i = 0; i < NODE_COUNT; i++) {
            float[] c = COLORS[colorIdx[i]];
            if (glow[i] > 0.01f) drawHalo(ax[i], ay[i], size[i], c, glow[i]);
            drawCube(ax[i], ay[i], size[i] * (1f + glow[i] * 0.25f), c,
                     0.55f + glow[i] * 0.4f, glow[i]);
        }

        // Bottom rule: green -> blue.
        GLUIRenderer.drawGradientH(x, y + height - 3, width, 3,
                Theme.GREEN_DEEP[0], Theme.GREEN_DEEP[1], Theme.GREEN_DEEP[2], 1f,
                Theme.BLUE[0], Theme.BLUE[1], Theme.BLUE[2], 1f);
    }
}