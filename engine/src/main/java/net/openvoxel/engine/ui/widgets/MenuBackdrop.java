package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;

import java.util.Random;

/**
 * Fullscreen menu backdrop: navy gradient, aurora glows, drifting isometric
 * voxel cubes, and the green-to-blue bottom rule - the same look as the
 * launcher banner and open-voxel.net homepage.
 * Add it FIRST in build() so real widgets sit above it for clicks.
 */
public class MenuBackdrop extends Widget {

    // Cube palettes (top face base colors): grass, water, purple - homepage set.
    private static final float[][] PALETTES = {
        {0.427f, 0.749f, 0.345f},  // #6dbf58 grass
        {0.306f, 0.788f, 0.961f},  // #4ec9f5 water
        {0.427f, 0.749f, 0.345f},  // grass (weighted)
        {0.306f, 0.788f, 0.961f},  // water (weighted)
        {0.541f, 0.427f, 0.749f},  // #8a6dbf purple
    };

    private static final int CUBE_COUNT = 16;

    private final float[] cx = new float[CUBE_COUNT];
    private final float[] cy = new float[CUBE_COUNT];
    private final float[] size = new float[CUBE_COUNT];
    private final float[] speed = new float[CUBE_COUNT];
    private final float[] bobPhase = new float[CUBE_COUNT];
    private final float[] opacity = new float[CUBE_COUNT];
    private final int[] palette = new int[CUBE_COUNT];
    private boolean seeded = false;
    private long lastNanos = 0;

    public MenuBackdrop(float x, float y, float w, float h) {
        super(x, y, w, h);
    }

    private void seed() {
        Random rng = new Random();
        for (int i = 0; i < CUBE_COUNT; i++) {
            cx[i] = rng.nextFloat();
            cy[i] = rng.nextFloat();
            size[i] = 18f + rng.nextFloat() * 46f;
            speed[i] = 14f + rng.nextFloat() * 26f;   // px per second
            bobPhase[i] = rng.nextFloat() * 6.2831f;
            opacity[i] = 0.10f + rng.nextFloat() * 0.18f;
            palette[i] = i % PALETTES.length;
        }
        seeded = true;
        lastNanos = System.nanoTime();
    }

    private static float clamp(float v) { return v > 1f ? 1f : Math.max(v, 0f); }

    private void drawCube(float px, float py, float s, float[] base, float alpha) {
        float hw = s / 2f;
        float hh = s / 4f;
        float bh = s / 2f;
        float tx = px, ty = py - bh / 2f;

        // top (brightest)
        GLUIRenderer.drawQuad(tx, ty - hh, tx + hw, ty, tx, ty + hh, tx - hw, ty,
                clamp(base[0] * 1.3f), clamp(base[1] * 1.3f), clamp(base[2] * 1.3f), alpha);
        // left (darkest)
        GLUIRenderer.drawQuad(tx - hw, ty, tx, ty + hh, tx, ty + hh + bh, tx - hw, ty + bh,
                base[0] * 0.7f, base[1] * 0.7f, base[2] * 0.7f, alpha);
        // right (mid)
        GLUIRenderer.drawQuad(tx + hw, ty, tx, ty + hh, tx, ty + hh + bh, tx + hw, ty + bh,
                base[0] * 0.95f, base[1] * 0.95f, base[2] * 0.95f, alpha);
    }

    @Override
    protected void renderWidget() {
        if (!seeded) seed();
        long now = System.nanoTime();
        float dt = (now - lastNanos) / 1_000_000_000f;
        if (dt > 0.1f) dt = 0.1f; // don't lurch after a breakpoint
        lastNanos = now;

        // Background: homepage aurora stack.
        float hh = height / 2f;
        GLUIRenderer.drawGradientV(x, y, width, hh,
                Theme.BG[0], Theme.BG[1], Theme.BG[2], 1f,
                0.051f, 0.071f, 0.125f, 1f);              // #0d1220
        GLUIRenderer.drawGradientV(x, y + hh, width, height - hh,
                0.051f, 0.071f, 0.125f, 1f,
                0.039f, 0.059f, 0.094f, 1f);              // #0a0f18
        // Blue glow top-right, green glow bottom-left (faked with fades).
        GLUIRenderer.drawGradientV(x + width * 0.45f, y, width * 0.55f, height * 0.5f,
                Theme.BLUE[0], Theme.BLUE[1], Theme.BLUE[2], 0.10f,
                Theme.BLUE[0], Theme.BLUE[1], Theme.BLUE[2], 0f);
        GLUIRenderer.drawGradientV(x, y + height * 0.55f, width * 0.5f, height * 0.45f,
                Theme.GREEN_DEEP[0], Theme.GREEN_DEEP[1], Theme.GREEN_DEEP[2], 0f,
                Theme.GREEN_DEEP[0], Theme.GREEN_DEEP[1], Theme.GREEN_DEEP[2], 0.12f);

        // Drifting cubes.
        for (int i = 0; i < CUBE_COUNT; i++) {
            cx[i] -= speed[i] * dt / width;
            bobPhase[i] += dt * 0.8f;
            if (cx[i] < -0.08f) {
                cx[i] = 1.08f;
                cy[i] = (float) Math.random();
            }
            float bob = (float) Math.sin(bobPhase[i]) * 6f;
            drawCube(x + cx[i] * width, y + 20 + cy[i] * (height - 60) + bob,
                     size[i], PALETTES[palette[i]], opacity[i]);
        }

        // Bottom rule: green -> blue.
        GLUIRenderer.drawGradientH(x, y + height - 3, width, 3,
                Theme.GREEN_DEEP[0], Theme.GREEN_DEEP[1], Theme.GREEN_DEEP[2], 1f,
                Theme.BLUE[0], Theme.BLUE[1], Theme.BLUE[2], 1f);
    }
}