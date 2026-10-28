package net.openvoxel.engine.ui;

import net.openvoxel.engine.VoxelEngine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * On-screen chat/message log (Minecraft-style). Lines fade out a few
 * seconds after arrival; the history stays available while the chat
 * input is open. Drawn in the 2D pass after the world, before F3 —
 * deliberately NOT a UIManager GUI, so it never captures the cursor.
 */
public final class ChatHud {
    /** Display lifetime for a line once the chat input closes. */
    private static final float LINE_LIFETIME_SEC = 8f;
    /** Lines kept in the scrollback (shown while chat input is open). */
    private static final int HISTORY_LIMIT = 100;
    /** Lines rendered when the input is closed (recent tail). */
    private static final int VISIBLE_WHEN_CLOSED = 8;

    public static final class Entry {
        public final String text;
        /** Seconds since added, for fade-out. */
        float age;

        Entry(String text) {
            this.text = text;
        }
    }

    private static final Deque<Entry> history = new ArrayDeque<>(HISTORY_LIMIT);
    /** True while the chat input screen is open — full history, no fading. */
    private static volatile boolean inputOpen = false;

    private ChatHud() {}

    /** Adds a line to the log. Safe from any thread (network reader). */
    public static void addLine(String text) {
        if (text == null) return;
        synchronized (history) {
            history.addLast(new Entry(text));
            while (history.size() > HISTORY_LIMIT) history.removeFirst();
        }
    }

    public static void setInputOpen(boolean open) {
        inputOpen = open;
        if (!open) {
            // Fresh lease of life for the tail so it doesn't instantly vanish.
            synchronized (history) {
                int n = Math.min(history.size(), VISIBLE_WHEN_CLOSED);
                java.util.Iterator<Entry> it = history.descendingIterator();
                for (int i = 0; i < n && it.hasNext(); i++) it.next().age = 0f;
            }
        }
    }

    public static boolean isInputOpen() { return inputOpen; }

    /** Ages lines; call once per frame from the engine loop. */
    public static void tick(float frameTimeSec) {
        if (inputOpen) return;
        synchronized (history) {
            for (Entry e : history) e.age += frameTimeSec;
        }
    }

    /** Word-wraps text to maxWidth. Splits on spaces; a single word longer
     *  than the limit is broken hard. Render-thread only (measures glyphs). */
    private static List<String> wrap(String text, float maxWidth) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            out.add("");
            return out;
        }
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ", -1)) {
            // Hard-break words wider than the whole panel.
            while (GLUIRenderer.getTextWidth(word) > maxWidth) {
                int n = 1;
                while (n < word.length()
                        && GLUIRenderer.getTextWidth(word.substring(0, n + 1)) <= maxWidth) {
                    n++;
                }
                if (line.length() > 0) {
                    out.add(line.toString());
                    line.setLength(0);
                }
                out.add(word.substring(0, n));
                word = word.substring(n);
            }
            if (line.length() == 0) {
                line.append(word);
            } else if (GLUIRenderer.getTextWidth(line + " " + word) <= maxWidth) {
                line.append(' ').append(word);
            } else {
                out.add(line.toString());
                line.setLength(0);
                line.append(word);
            }
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
    }

    /** Draws the log if the world is active. Call after StatusHud, before DebugOverlay. */
    public static void render(VoxelEngine engine) {
        if (!engine.isWorldActive()) return;
        // UI space is window coordinates, not the camera's framebuffer size.
        int[] aspect = new int[]{1280, 720};
        long win = net.openvoxel.engine.ui.UIManager.get().getWindow();
        if (win != 0) {
            int[] w = new int[1], h = new int[1];
            org.lwjgl.glfw.GLFW.glfwGetWindowSize(win, w, h);
            aspect[0] = w[0]; aspect[1] = h[0];
        }

        List<Entry> visible = new ArrayList<>();
        synchronized (history) {
            if (inputOpen) {
                visible.addAll(history);
            } else {
                int n = Math.min(history.size(), VISIBLE_WHEN_CLOSED);
                java.util.Iterator<Entry> it = history.descendingIterator();
                for (int i = 0; i < n && it.hasNext(); i++) {
                    Entry e = it.next();
                    if (e.age < LINE_LIFETIME_SEC) visible.add(0, e);
                }
            }
        }
        if (visible.isEmpty()) return;

        GLUIRenderer.setup2DRendering(aspect[0], aspect[1]);
        try {
            float lineH = GLUIRenderer.getFontHeight() + 3f;
            float x = 6f;
            // Wrap long messages to roughly half the screen (like MC's chat).
            float maxTextW = Math.min(aspect[0] * 0.45f, 520f);
            // Wrapped segments carry their owning entry so each message fades
            // on its own clock.
            List<String> lines = new ArrayList<>();
            List<Entry> owners = new ArrayList<>();
            for (Entry e : visible) {
                for (String s : wrap(e.text, maxTextW)) {
                    lines.add(s);
                    owners.add(e);
                }
            }

            // Bottom-left, above the hearts row (StatusHud draws at h-58)
            // and clear of the chat input box (bottom 28px).
            float y = aspect[1] - 72f - lineH * lines.size();

            // Fading lines (input closed) get a dimmer backing panel.
            float panelAlpha = inputOpen ? 0.55f : 0.35f;
            // Panel is ALWAYS the full wrap width (no per-line ragged right
            // edge), and extends a little above the first line of text.
            float panelW = maxTextW + 12f;
            // drawText's y is the BASELINE: glyphs extend ~fontH above it.
            // Give the panel a full font-height of headroom above the first
            // baseline plus padding, so the text sits inside the box.
            float panelH = lineH * lines.size() + 14f;
            GLUIRenderer.drawPanel(x - 4f, y - GLUIRenderer.getFontHeight() - 6f, panelW, panelH,
                    0.02f, 0.02f, 0.03f, panelAlpha);

            for (int i = 0; i < lines.size(); i++) {
                String s = lines.get(i);
                float alpha = 1f;
                if (!inputOpen) {
                    // Fade the last 2 seconds of a line's life.
                    float remain = LINE_LIFETIME_SEC - owners.get(i).age;
                    alpha = Math.max(0f, Math.min(1f, remain / 2f));
                }
                GLUIRenderer.drawText(s, x, y, 1f, 1f, 1f, alpha);
                y += lineH;
            }
        } finally {
            GLUIRenderer.restore3DRendering();
        }
    }
}
