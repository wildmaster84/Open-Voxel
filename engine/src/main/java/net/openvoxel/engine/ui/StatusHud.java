package net.openvoxel.engine.ui;

import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.item.Inventory;
import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.ui.widgets.ItemSlot;

/**
 * In-game status HUD: hearts row (health) and the death overlay with
 * respawn. Drawn in the 2D pass after the world, before F3.
 */
public final class StatusHud {
    private StatusHud() {}

    /** Pixel-art heart on an 8x8 grid, scaled to the given size.
     *  Row bitmasks: row 0 top. 1 = fill, drawn as rects. */
    private static final int[] HEART_ROWS = {
        0b01100110,
        0b11111111,
        0b11111111,
        0b11111111,
        0b01111110,
        0b00111100,
        0b00011000,
        0b00000000
    };

    public static void render(VoxelEngine engine) {
        if (!engine.isWorldActive()) return;
        net.openvoxel.engine.entity.PlayerEntity p = engine.getLocalPlayer();
        if (p == null) return;

        // UI space is window coordinates (the mouse's space); the camera
        // aspect is framebuffer-sized for the 3D pass — wrong here on
        // DPI-scaled displays.
        int[] aspect = new int[]{1280, 720};
        long win = net.openvoxel.engine.ui.UIManager.get().getWindow();
        if (win != 0) {
            int[] w = new int[1], h = new int[1];
            org.lwjgl.glfw.GLFW.glfwGetWindowSize(win, w, h);
            aspect[0] = w[0]; aspect[1] = h[0];
        }

        GLUIRenderer.setup2DRendering(aspect[0], aspect[1]);

        if (p.dead) {
            renderDeathScreen(aspect[0], aspect[1]);
        } else {
            renderHearts(p, aspect[0], aspect[1]);
            renderHotbar(p, aspect[0], aspect[1]);
            renderHeldItem(p, aspect[0], aspect[1]);
        }

        GLUIRenderer.restore3DRendering();
    }

    /** Hearts row: 10 hearts, half-heart steps, above the hotbar position. */
    private static void renderHearts(net.openvoxel.engine.entity.PlayerEntity p, int w, int h) {
        float size = 14f;
        float gap = 3f;
        float total = 10 * size + 9 * gap;
        float x0 = (w - total) / 2f;
        float y = h - 58f; // clear of the chat input box (bottom 28px)

        for (int i = 0; i < 10; i++) {
            float x = x0 + i * (size + gap);
            drawHeart(x, y, size, 0.15f, 0.05f, 0.05f, 0.55f); // empty background
            float hp = p.health - i * 2f;
            if (hp >= 2f) {
                drawHeart(x, y, size, 0.85f, 0.12f, 0.15f, 1f);
            } else if (hp >= 1f) {
                drawHeartHalf(x, y, size, 0.85f, 0.12f, 0.15f, 1f);
            }
        }
    }

    private static void drawHeart(float x, float y, float size,
                                 float r, float g, float b, float a) {
        float px = size / 8f;
        for (int row = 0; row < HEART_ROWS.length; row++) {
            int mask = HEART_ROWS[row];
            if (mask == 0) continue;
            drawRun(x, y, size, px, row, mask, 0, 8, r, g, b, a);
        }
    }

    /** Hotbar row: inventory slots 40-49 (slot 40 = the main hand),
     *  directly under the hearts. Reads the live inventory mirror the
     *  net code keeps in the local player entity. */
    private static void renderHotbar(net.openvoxel.engine.entity.PlayerEntity p, int w, int h) {
        Inventory inv = p.inventory();
        if (inv.size() < 50) return; // no hotbar row in this inventory

        float slot = 34f;
        float gap = 2f;
        float total = 10 * slot + 9 * gap;
        float x0 = (w - total) / 2f;
        float y = h - 42f; // hearts end at h-44; 2px gap

        for (int i = 0; i < 10; i++) {
            ItemStack stack = inv.get(40 + i);
            float x = x0 + i * (slot + gap);
            boolean isSelected = (i == p.hotbarSelection());

            GLUIRenderer.drawRect(x, y, slot, slot,
                    Theme.SUNKEN[0], Theme.SUNKEN[1], Theme.SUNKEN[2], Theme.SUNKEN[3]);
            // The selected slot IS the main hand (pointer semantics).
            float[] bc = isSelected ? Theme.BLUE : Theme.BORDER;
        GLUIRenderer.drawBorder(x, y, slot, slot, 1f, bc[0], bc[1], bc[2], bc[3]);

            if (stack != null) {
                ItemSlot.drawStackIcon(stack, x + slot / 2f, y + slot / 2f, slot - 10f);
                if (stack.count() > 1) {
                    drawCount(String.valueOf(stack.count()),
                            x + slot - 4f, y + slot - 2f);
                }
            }
        }
    }

    /** The item currently in the main hand, bottom-right: backing panel,
     *  icon, stack count, and the item name above. */
    private static void renderHeldItem(net.openvoxel.engine.entity.PlayerEntity p, int w, int h) {
        ItemStack held = p.mainHand();
        if (held == null) return;

        float size = 44f;
        float pad = 8f;
        float cx = w - pad - size / 2f;
        float cy = h - pad - size / 2f;

        GLUIRenderer.drawRect(cx - size / 2f - 4f, cy - size / 2f - 4f,
                size + 8f, size + 8f, 0f, 0f, 0f, 0.35f);
        ItemSlot.drawStackIcon(held, cx, cy, size);
        if (held.count() > 1) {
            drawCount(String.valueOf(held.count()),
                    cx + size / 2f, cy + size / 2f);
        }

        String name = held.material().itemName();
        float scale = 0.8f;
        float tw = GLUIRenderer.getTextWidth(name) * scale;
        float ty = cy - size / 2f - 4f - GLUIRenderer.getFontHeight() * scale;
        GLUIRenderer.drawText(name, w - pad - tw, ty, scale, 1f, 1f, 1f, 0.9f);
    }

    /** Stack count in the bottom-right corner of a box (MC convention):
     *  black drop shadow + white text, right-aligned at (right, bottom). */
    private static void drawCount(String s, float right, float bottom) {
        float scale = 0.7f;
        float tw = GLUIRenderer.getTextWidth(s) * scale;
        float th = GLUIRenderer.getFontHeight() * scale;
        float tx = right - tw;
        float ty = bottom - th;
        GLUIRenderer.drawText(s, tx + 1, ty + 1, scale, 0f, 0f, 0f, 0.9f);
        GLUIRenderer.drawText(s, tx, ty, scale, 1f, 1f, 1f, 1f);
    }

    /** Left half only (half-heart). */
    private static void drawHeartHalf(float x, float y, float size,
                                      float r, float g, float b, float a) {
        float px = size / 8f;
        for (int row = 0; row < HEART_ROWS.length; row++) {
            int mask = HEART_ROWS[row];
            if (mask == 0) continue;
            drawRun(x, y, size, px, row, mask, 0, 4, r, g, b, a);
        }
    }

    /** Draws one row of the heart grid, merging consecutive set pixels.
     *  Columns [from, to) of the 8-wide grid. */
    private static void drawRun(float x, float y, float size, float px,
                                int row, int mask, int from, int to,
                                float r, float g, float b, float a) {
        int col = from;
        while (col < to) {
            if ((mask & (0x80 >> col)) == 0) { col++; continue; }
            int start = col;
            while (col < to && (mask & (0x80 >> col)) != 0) col++;
            GLUIRenderer.drawRect(x + start * px, y + row * px,
                (col - start) * px, px, r, g, b, a);
        }
    }

    /** Red vignette + "You died" + respawn hint. */
    private static void renderDeathScreen(int w, int h) {
        GLUIRenderer.drawRect(0, 0, w, h, 0.35f, 0.02f, 0.02f, 0.45f);

        String title = "You died";
        float tw = GLUIRenderer.getTextWidth(title);
        GLUIRenderer.drawText(title, (w - tw) / 2f, h * 0.4f, 0.9f, 0.1f, 0.1f, 1f);

        String sub = "Press R to respawn";
        float sw = GLUIRenderer.getTextWidth(sub);
        GLUIRenderer.drawText(sub, (w - sw) / 2f, h * 0.4f + 24f, 0.8f, 0.8f, 0.8f, 1f);
    }
}
