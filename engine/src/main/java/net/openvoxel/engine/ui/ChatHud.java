package net.openvoxel.engine.ui;

import net.openvoxel.engine.VoxelEngine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

public final class ChatHud {
    private static final float LINE_LIFETIME_SEC = 8f;
    private static final int HISTORY_LIMIT = 100;
    private static final int VISIBLE_WHEN_CLOSED = 8;

    public static final class Entry {
        public final String text;
        float age;

        Entry(String text) {
            this.text = text;
        }
    }

    private static final Deque<Entry> history = new ArrayDeque<>(HISTORY_LIMIT);
    private static volatile boolean inputOpen = false;

    private ChatHud() {}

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
            synchronized (history) {
                int n = Math.min(history.size(), VISIBLE_WHEN_CLOSED);
                java.util.Iterator<Entry> it = history.descendingIterator();
                for (int i = 0; i < n && it.hasNext(); i++) it.next().age = 0f;
            }
        }
    }

    public static boolean isInputOpen() { return inputOpen; }

    public static void tick(float frameTimeSec) {
        if (inputOpen) return;
        synchronized (history) {
            for (Entry e : history) e.age += frameTimeSec;
        }
    }

    private static List<String> wrap(String text, float maxWidth) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            out.add("");
            return out;
        }
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ", -1)) {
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

    public static void render(VoxelEngine engine) {
        if (!engine.isWorldActive()) return;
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
            float maxTextW = Math.min(aspect[0] * 0.45f, 520f);
            List<String> lines = new ArrayList<>();
            List<Entry> owners = new ArrayList<>();
            for (Entry e : visible) {
                for (String s : wrap(e.text, maxTextW)) {
                    lines.add(s);
                    owners.add(e);
                }
            }

            float y = aspect[1] - 72f - lineH * lines.size();
            float panelAlpha = inputOpen ? 0.55f : 0.35f;
            float panelW = maxTextW + 12f;
            float panelH = lineH * lines.size() + 14f;
            GLUIRenderer.drawPanel(x - 4f, y - GLUIRenderer.getFontHeight() - 6f, panelW, panelH,
                    0.02f, 0.02f, 0.03f, panelAlpha);

            for (int i = 0; i < lines.size(); i++) {
                String s = lines.get(i);
                float alpha = 1f;
                if (!inputOpen) {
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
