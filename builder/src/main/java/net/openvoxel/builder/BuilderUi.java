package net.openvoxel.builder;

import net.openvoxel.engine.gfx.Gfx;
import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;

/**
 * Shared chrome vocabulary for the builder: cards, header strips, rows,
 * scrollbars and scissor clips. One place for the editor's look so every
 * panel (hierarchy, palette, inspector, canvas, toolbar) agrees.
 */
final class BuilderUi {
    private BuilderUi() {}

    static final float[] CARD     = Theme.PANEL;
    static final float[] HEAD_BG  = {0.086f, 0.112f, 0.184f, 1f};
    static final float[] SUNKEN   = Theme.SUNKEN;
    static final float[] BORDER   = Theme.BORDER;
    static final float[] HOVER    = Theme.HOVER;
    static final float[] SELECTED = Theme.SELECTED;
    static final float[] TEXT     = Theme.TEXT;
    static final float[] DIM      = Theme.TEXT_DIM;
    static final float[] ACCENT   = Theme.BLUE;
    static final float[] OK       = Theme.GREEN;
    static final float[] OK_DEEP  = Theme.GREEN_DEEP;
    static final float[] WARN     = Theme.RED;
    static final float[] DARK     = Theme.BG;

    static final float HEADER_H = 26f;
    static final float ROW_H    = 22f;

    // ------------------------------------------------------------ surfaces

    static void card(float x, float y, float w, float h) {
        GLUIRenderer.drawPanel(x, y, w, h, CARD[0], CARD[1], CARD[2], CARD[3]);
        GLUIRenderer.drawBorder(x, y, w, h, 1f, BORDER[0], BORDER[1], BORDER[2], BORDER[3]);
    }

    /** Header strip inside a card; content starts at y + HEADER_H + 1. */
    static void cardHeader(float x, float y, float w, String title) {
        cardHeader(x, y, w, title, null);
    }

    static void cardHeader(float x, float y, float w, String title, String right) {
        GLUIRenderer.drawPanel(x + 1, y + 1, w - 2, HEADER_H - 1,
                HEAD_BG[0], HEAD_BG[1], HEAD_BG[2], HEAD_BG[3]);
        GLUIRenderer.drawPanel(x + 1, y + HEADER_H, w - 2, 1,
                BORDER[0], BORDER[1], BORDER[2], 0.75f);
        text(title, x + 10, y + 1, HEADER_H - 1, 0.85f, DIM);
        if (right != null && !right.isEmpty()) {
            textRight(right, x + w - 10, y + 1, HEADER_H - 1, 0.85f, DIM);
        }
    }

    /** Row background: selected (fill + accent bar) or hover fill. */
    static void rowBg(float x, float y, float w, float h, boolean hover, boolean sel) {
        if (sel) {
            GLUIRenderer.drawPanel(x, y, w, h, SELECTED[0], SELECTED[1], SELECTED[2], SELECTED[3]);
            GLUIRenderer.drawPanel(x, y, 3, h, ACCENT[0], ACCENT[1], ACCENT[2], ACCENT[3]);
        } else if (hover) {
            GLUIRenderer.drawPanel(x, y, w, h, HOVER[0], HOVER[1], HOVER[2], HOVER[3]);
        }
    }

    static void dividerH(float x, float y, float w) {
        GLUIRenderer.drawPanel(x, y, w, 1, BORDER[0], BORDER[1], BORDER[2], 0.7f);
    }

    static void dividerV(float x, float y, float h) {
        GLUIRenderer.drawPanel(x, y, 1, h, BORDER[0], BORDER[1], BORDER[2], 0.7f);
    }

    // ---------------------------------------------------------------- text

    /** Draw text vertically centred in [topY, topY + lineH] (drawText takes a baseline). */
    static void text(String s, float x, float topY, float lineH, float scale, float[] c) {
        if (s == null || s.isEmpty()) return;
        float th = GLUIRenderer.getFontHeight() * scale;
        float baseline = topY + (lineH - th) / 2f + th * 0.75f;
        GLUIRenderer.drawText(s, x, baseline, scale, c[0], c[1], c[2], c[3]);
    }

    static void textRight(String s, float rightX, float topY, float lineH, float scale, float[] c) {
        if (s == null || s.isEmpty()) return;
        text(s, rightX - textW(s, scale), topY, lineH, scale, c);
    }

    static float textW(String s, float scale) {
        return GLUIRenderer.getTextWidth(s) * scale;
    }

    /** Trim with ".." so the string fits maxW. */
    static String fit(String s, float maxW, float scale) {
        if (s == null) return "";
        if (textW(s, scale) <= maxW) return s;
        String t = s;
        while (t.length() > 1 && textW(t + "..", scale) > maxW) t = t.substring(0, t.length() - 1);
        return t + "..";
    }

    // ----------------------------------------------------------- scrollbar

    static void scrollbar(float x, float y, float h, float contentH, float scroll, float viewH) {
        if (contentH <= viewH) return;
        GLUIRenderer.drawPanel(x, y, 4, h, BORDER[0], BORDER[1], BORDER[2], 0.35f);
        float thumbH = Math.max(20f, h * viewH / contentH);
        float max = Math.max(1f, contentH - viewH);
        float thumbY = y + (h - thumbH) * Math.min(1f, Math.max(0f, scroll / max));
        GLUIRenderer.drawPanel(x, thumbY, 4, thumbH, ACCENT[0], ACCENT[1], ACCENT[2], 0.75f);
    }

    // --------------------------------------------------------------- clip

    static final class Clip {
        final int[] box = new int[4];
        final boolean was;
        Clip(int[] box, boolean was) {
            System.arraycopy(box, 0, this.box, 0, 4);
            this.was = was;
        }
    }

    /** Scissor to a window-space rect (fb-scale aware); pair with unclip(). */
    static Clip clip(float x, float y, float w, float h) {
        Gfx gfx = Gfx.get();
        int[] saved = new int[4];
        gfx.getScissorBox(saved);
        boolean was = gfx.isScissorEnabled();
        GLUIRenderer.flush();
        float sx = GLUIRenderer.getFbScaleX(), sy = GLUIRenderer.getFbScaleY();
        int physH = Math.round(GLUIRenderer.getWindowHeight() * sy);
        gfx.setScissor(true,
                Math.round(x * sx),
                Math.round(physH - (y + h) * sy),
                Math.max(0, Math.round(w * sx)),
                Math.max(0, Math.round(h * sy)));
        return new Clip(saved, was);
    }

    static void unclip(Clip c) {
        GLUIRenderer.flush();
        Gfx gfx = Gfx.get();
        if (c.was) gfx.setScissor(true, c.box[0], c.box[1], c.box[2], c.box[3]);
        else gfx.setScissor(false, 0, 0, 0, 0);
    }

    /** A non-interactive widget that just paints (static chrome under widgets). */
    static net.openvoxel.engine.ui.widgets.Widget painter(float x, float y, float w, float h, Runnable paint) {
        return new net.openvoxel.engine.ui.widgets.Widget(x, y, w, h) {
            @Override
            protected void renderWidget() {
                paint.run();
            }
        };
    }
}
