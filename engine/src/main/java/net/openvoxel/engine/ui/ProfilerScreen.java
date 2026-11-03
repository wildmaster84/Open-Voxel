package net.openvoxel.engine.ui;

import net.openvoxel.engine.Settings;
import net.openvoxel.engine.debug.Profiler;
import net.openvoxel.engine.gui.GUI;
import net.openvoxel.engine.rendering.Camera;

import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Spark-style profiler UI (F6): live sampling call tree per thread with
 * total/self time, expandable rows, selectable window and interval.
 *
 * Custom-drawn (not widget-built): the tree is dense text, and row
 * hitboxes are computed directly from layout. Aggregation runs on a
 * background executor; the render thread only reads finished snapshots.
 */
public final class ProfilerScreen extends GUI {
    private static final long[] WINDOWS_MS = {5_000, 15_000, 30_000, 60_000};
    private static final long REFRESH_NANOS = 400_000_000L;

    private final Camera camera; // nullable (menu mode)
    private int winW, winH;

    private int windowIdx = 2;                 // default 30 s
    private boolean paused;
    private String selectedThread;             // null = busiest thread
    private final Set<String> collapsed = new HashSet<>();
    private float scroll;                      // in rows

    private volatile Profiler.Snapshot snap;
    private volatile List<Row> rows = new ArrayList<>();
    private volatile String selectedThreadName;
    private volatile boolean refreshing;
    private long lastRefreshNanos;

    private final ExecutorService aggregator = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "profiler-ui");
        t.setDaemon(true);
        return t;
    });

    /** Layout state from the last render, used to route clicks. */
    private static final class Zone {
        final float x, y, w, h;
        final String id;
        Zone(float x, float y, float w, float h, String id) {
            this.x = x; this.y = y; this.w = w; this.h = h; this.id = id;
        }
    }
    private final List<Zone> zones = new ArrayList<>();

    private static final class Row {
        final Profiler.Node node;
        final int depth;
        final boolean hasKids;
        Row(Profiler.Node node, int depth, boolean hasKids) {
            this.node = node; this.depth = depth; this.hasKids = hasKids;
        }
    }

    public ProfilerScreen(Camera camera) {
        this.camera = camera;
    }

    @Override
    public void onOpen() {
        if (!Profiler.isRunning()) Profiler.start();
        if (camera != null) camera.getInputHandler().paused = true;
        lastRefreshNanos = 0; // refresh immediately
    }

    @Override
    public void onClose() {
        aggregator.shutdownNow();
        // The sampler MUST stop with the screen: Thread.getAllStackTraces()
        // every 5ms is a global JVM safepoint on JDK 11 — with it left running
        // (it never was before), every phase of the game took multi-ms
        // safepoint pauses that look nothing like GC in the logs.
        Profiler.stop();
        if (camera != null) camera.getInputHandler().paused = false;
    }

    @Override
    public void onTick(long tickDelta) {
        if (paused) return;
        long now = System.nanoTime();
        if (now - lastRefreshNanos < REFRESH_NANOS || refreshing) return;
        lastRefreshNanos = now;
        refreshing = true;
        final long windowMs = WINDOWS_MS[windowIdx];
        aggregator.execute(() -> {
            try {
                Profiler.Snapshot s = Profiler.snapshot(windowMs);
                this.snap = s;
                rebuildView();
            } catch (Throwable t) {
                System.err.println("[profiler] refresh failed: " + t);
            } finally {
                refreshing = false;
            }
        });
    }

    /**
     * Re-flatten rows from the CURRENT snapshot + collapse set. Pure local
     * view operation — thread switching and folding work on the frozen
     * snapshot while paused, so the spike under investigation never moves.
     */
    private void rebuildView() {
        Profiler.Snapshot s = snap;
        Profiler.ThreadView tv = s == null ? null : pickThread(s, selectedThread);
        Set<String> collapsedCopy = new HashSet<>(collapsed);
        List<Row> out = new ArrayList<>(256);
        if (tv != null) flatten(tv.root, 0, collapsedCopy, out);
        this.selectedThreadName = tv != null ? tv.name : null;
        this.rows = out;
    }

    private static Profiler.ThreadView pickThread(Profiler.Snapshot s, String want) {
        if (s.threads.isEmpty()) return null;
        if (want != null)
            for (Profiler.ThreadView tv : s.threads)
                if (tv.name.equals(want)) return tv;
        return s.threads.get(0);
    }

    /** DFS respecting the collapsed set; children sorted by total desc. */
    private static void flatten(Profiler.Node node, int depth,
                               Set<String> collapsed, List<Row> out) {
        List<Profiler.Node> kids = new ArrayList<>(node.children().values());
        kids.sort((a, b) -> Long.compare(b.total(), a.total()));
        for (Profiler.Node c : kids) {
            boolean hasKids = !c.children().isEmpty();
            out.add(new Row(c, depth, hasKids));
            if (hasKids && !collapsed.contains(c.path))
                flatten(c, depth + 1, collapsed, out);
        }
    }

    // ------------------------------------------------------------------
    // Input
    // ------------------------------------------------------------------

    @Override
    public void onMouseClick(int x, int y, int button) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return;
        for (int i = zones.size() - 1; i >= 0; i--) {
            Zone z = zones.get(i);
            if (x >= z.x && x < z.x + z.w && y >= z.y && y < z.y + z.h) {
                handleZone(z.id);
                return;
            }
        }
    }

    private void handleZone(String id) {
        if (id.equals("pause")) {
            paused = !paused;
            if (!paused) lastRefreshNanos = 0; // resume: refresh immediately
            return;
        }
        if (id.equals("unfold")) {
            collapsed.clear();
            rebuildView();
            return;
        }
        if (id.startsWith("win:")) {
            windowIdx = Integer.parseInt(id.substring(4));
            lastRefreshNanos = 0; // applies on next refresh (or on resume)
            return;
        }
        if (id.startsWith("int:")) {
            Profiler.setIntervalMs(Integer.parseInt(id.substring(4)));
            lastRefreshNanos = 0; // applies on next refresh (or on resume)
            return;
        }
        if (id.startsWith("thread:")) {
            selectedThread = id.substring(7);
            collapsed.clear();
            scroll = 0;
            rebuildView(); // local: works while paused, snapshot stays frozen
            return;
        }
        if (id.startsWith("row:")) {
            int idx = Integer.parseInt(id.substring(4));
            List<Row> r = rows;
            if (idx >= 0 && idx < r.size()) {
                Profiler.Node n = r.get(idx).node;
                if (!collapsed.remove(n.path)) collapsed.add(n.path);
                rebuildView(); // local: fold/unfold works while paused
            }
        }
    }

    @Override
    public void onScroll(int x, int y, double dy) {
        scroll -= dy * 3f;
        // clamped during render (row count is known there)
    }

    @Override
    public void onKeyPress(int key) {
        if (key == GLFW.GLFW_KEY_ESCAPE || key == Settings.get().bind("profiler")) {
            UIManager.get().closeTopGUI();
        }
    }

    // ------------------------------------------------------------------
    // Render
    // ------------------------------------------------------------------

    @Override
    public void render() {
        int[] w = new int[1], h = new int[1];
        GLFW.glfwGetWindowSize(UIManager.get().getWindow(), w, h);
        winW = w[0]; winH = h[0];

        double[] mx = new double[1], my = new double[1];
        GLFW.glfwGetCursorPos(UIManager.get().getWindow(), mx, my);
        float mouseX = (float) mx[0], mouseY = (float) my[0];

        GLUIRenderer.setup2DRendering(winW, winH);
        zones.clear();

        float fontH = GLUIRenderer.getFontHeight();
        float lineH = fontH + 2f;
        float x0 = 12f;

        // backdrop
        GLUIRenderer.drawRect(0, 0, winW, winH, 0.06f, 0.07f, 0.09f, 0.96f);

        Profiler.Snapshot s = snap;
        List<Row> r = rows;

        // ---- line 1: summary ----
        float y = 8f + fontH;
        float coverage = 0f;
        String summary;
        if (s == null || s.threads.isEmpty()) {
            summary = "Profiler  -  collecting samples...";
        } else {
            float spanMs = s.windowNanos / 1_000_000f;
            coverage = spanMs > 0
                    ? Math.min(1f, (s.sampleCount * (float) s.intervalMs) / spanMs)
                    : 0f;
            summary = String.format(
                    "Profiler  -  window %ds  -  interval %dms  -  %,d samples  -  coverage %.0f%%  -  %d threads",
                    WINDOWS_MS[windowIdx] / 1000, s.intervalMs, s.sampleCount,
                    coverage * 100f, s.threads.size());
        }
        GLUIRenderer.drawText(summary, x0, y, 1f, 0.9f, 0.92f, 0.95f, 1f);

        // ---- line 2: controls ----
        y += lineH + 4f;
        float cx = x0;
        cx = control(cx, y, paused ? "Resume" : "Pause", "pause",
                paused ? 0.3f : 0.85f, paused ? 0.85f : 0.85f, paused ? 0.4f : 0.9f);
        cx += 10f;
        String[] winLabels = {"5s", "15s", "30s", "60s"};
        for (int i = 0; i < winLabels.length; i++) {
            boolean on = i == windowIdx;
            cx = control(cx, y, winLabels[i], "win:" + i,
                    on ? 0.35f : 0.75f, on ? 0.8f : 0.78f, on ? 0.45f : 0.82f);
        }
        cx += 10f;
        int curInt = Profiler.getIntervalMs();
        int[] ints = {1, 5, 10};
        for (int v : ints) {
            boolean on = v == curInt;
            cx = control(cx, y, v + "ms", "int:" + v,
                    on ? 0.35f : 0.75f, on ? 0.8f : 0.78f, on ? 0.45f : 0.82f);
        }
        cx += 10f;
        control(cx, y, "Unfold all", "unfold", 0.75f, 0.78f, 0.82f);

        // ---- thread tabs (wrapped, max 4 rows) ----
        y += lineH + 4f;
        if (s != null && !s.threads.isEmpty()) {
            float tx = x0;
            int rowsUsed = 1;
            boolean overflow = false;
            for (Profiler.ThreadView tv : s.threads) {
                String label = String.format("%s %.1f%%", trunc(tv.name, 24),
                        100f * tv.samples / Math.max(1, s.sampleCount));
                float tw = GLUIRenderer.getTextWidth(label);
                if (tx + tw + 6f > winW - 12f) {
                    rowsUsed++;
                    if (rowsUsed > 4) { overflow = true; break; }
                    tx = x0;
                    y += lineH + 2f;
                }
                boolean sel = tv.name.equals(selectedThreadName);
                if (sel) {
                    GLUIRenderer.drawRect(tx - 3f, y - fontH - 2f, tw + 6f, lineH + 4f,
                            0.25f, 0.45f, 0.3f, 0.6f);
                }
                zones.add(new Zone(tx - 3f, y - fontH - 2f, tw + 16f, lineH + 4f,
                        "thread:" + tv.name));
                GLUIRenderer.drawText(label, tx, y, 1f,
                        sel ? 0.6f : 0.75f, sel ? 0.95f : 0.8f, sel ? 0.65f : 0.85f, 1f);
                tx += tw + 18f;
            }
            if (overflow) {
                GLUIRenderer.drawText("...", tx, y, 1f, 0.5f, 0.5f, 0.55f, 1f);
            }
        }

        // ---- line 4: column headers ----
        y += lineH + 6f;
        float colSelfMs = winW - 216f, colSelfPct = winW - 150f;
        float colTotMs = winW - 78f, colTotPct = winW - 12f;
        GLUIRenderer.drawText("Call tree", x0, y, 1f, 0.55f, 0.58f, 0.62f, 1f);
        rightText("self ms", colSelfMs, y, 0.55f, 0.58f, 0.62f);
        rightText("self %", colSelfPct, y, 0.55f, 0.58f, 0.62f);
        rightText("total ms", colTotMs, y, 0.55f, 0.58f, 0.62f);
        rightText("total %", colTotPct, y, 0.55f, 0.58f, 0.62f);

        // ---- rows ----
        float rowsTop = y + lineH + 2f;
        float footerH = fontH + 14f;
        float rowsBottom = winH - footerH;
        float rowsH = rowsBottom - rowsTop;
        int visibleRows = Math.max(1, (int) (rowsH / lineH));

        int totalRows = r.size();
        float maxScroll = Math.max(0f, totalRows - visibleRows);
        if (scroll < 0f) scroll = 0f;
        if (scroll > maxScroll) scroll = maxScroll;
        int first = (int) scroll;

        Profiler.ThreadView tv = null;
        long threadSamples = 1;
        if (s != null) {
            tv = pickThread(s, selectedThread);
            if (tv != null) threadSamples = Math.max(1, tv.samples);
        }
        float interval = s != null ? s.intervalMs : 5f;

        int hoverRow = -1;
        // Rows are drawn/hit-tested one font ascent ABOVE their baseline
        // (ry - fontH - 1), so the band origin is rowsTop - fontH - 1, not
        // rowsTop — using the baseline here made hover land one row high.
        float bandTop = rowsTop - fontH - 1f;
        if (mouseY >= bandTop && mouseY < rowsBottom) {
            hoverRow = first + (int) Math.floor((mouseY - bandTop) / lineH);
            if (hoverRow < first) hoverRow = first;
        }

        int clipEnd = Math.min(totalRows, first + visibleRows + 1);
        for (int i = first; i < clipEnd; i++) {
            Row row = r.get(i);
            float ry = rowsTop + (i - first) * lineH;
            Profiler.Node n = row.node;

            if (i == hoverRow) {
                GLUIRenderer.drawRect(0, ry - fontH - 1f, winW, lineH,
                        0.16f, 0.2f, 0.28f, 0.8f);
            }
            zones.add(new Zone(0, ry - fontH - 1f, winW, lineH, "row:" + i));

            float nx = x0 + row.depth * 14f;
            String marker = row.hasKids
                    ? (collapsed.contains(n.path) ? "+" : "-") : " ";
            GLUIRenderer.drawText(marker, nx, ry, 1f, 0.5f, 0.55f, 0.6f, 1f);

            float totPct = 100f * n.total() / threadSamples;
            float selfPct = 100f * n.self() / threadSamples;
            float[] tc = pctColor(totPct);
            String name = n.frame;
            float nameW = (colSelfMs - 24f) - (nx + 14f);
            name = clipText(name, nameW);
            GLUIRenderer.drawText(name, nx + 14f, ry, 1f, tc[0], tc[1], tc[2], 1f);

            rightText(String.format("%.1f", n.self() * interval),
                    colSelfMs, ry, 0.55f, 0.58f, 0.62f);
            rightText(String.format("%.1f", selfPct),
                    colSelfPct, ry, 0.55f, 0.58f, 0.62f);
            rightText(String.format("%.1f", n.total() * interval),
                    colTotMs, ry, tc[0] * 0.8f, tc[1] * 0.8f, tc[2] * 0.8f);
            rightText(String.format("%.1f", totPct),
                    colTotPct, ry, tc[0], tc[1], tc[2]);
        }

        // scrollbar
        if (totalRows > visibleRows) {
            float trackX = winW - 6f;
            GLUIRenderer.drawRect(trackX, rowsTop, 3f, rowsH, 0.2f, 0.22f, 0.25f, 0.9f);
            float thumbH = Math.max(20f, rowsH * visibleRows / (float) totalRows);
            float thumbY = rowsTop + (rowsH - thumbH) * (scroll / maxScroll);
            GLUIRenderer.drawRect(trackX, thumbY, 3f, thumbH, 0.5f, 0.55f, 0.6f, 1f);
        }

        // ---- footer ----
        float fy = winH - 10f;
        String hoverPath = "";
        if (hoverRow >= 0 && hoverRow < totalRows) {
            hoverPath = "   " + r.get(hoverRow).node.path.replace("|", " < ");
        }
        String hint = "ESC / F6 close  -  click row to fold/unfold  -  scroll to pan"
                + (tv != null ? "  -  thread: " + tv.name : "");
        GLUIRenderer.drawText(hint, x0, fy, 1f, 0.5f, 0.52f, 0.55f, 1f);
        if (!hoverPath.isEmpty()) {
            float hw = GLUIRenderer.getTextWidth(hoverPath);
            GLUIRenderer.drawText(hoverPath, winW - 12f - hw, fy, 1f,
                    0.6f, 0.75f, 0.85f, 1f);
        }

        GLUIRenderer.restore3DRendering();
    }

    /** Draws a small control chip; returns the x just past it. */
    private float control(float x, float y, String label, String id,
                           float r, float g, float b) {
        float tw = GLUIRenderer.getTextWidth(label);
        float fontH = GLUIRenderer.getFontHeight();
        zones.add(new Zone(x - 3f, y - fontH - 2f, tw + 10f, fontH + 6f, id));
        GLUIRenderer.drawText(label, x, y, 1f, r, g, b, 1f);
        return x + tw + 12f;
    }

    private static void rightText(String text, float rightEdge, float y,
                                  float r, float g, float b) {
        GLUIRenderer.drawText(text, rightEdge - GLUIRenderer.getTextWidth(text), y,
                1f, r, g, b, 1f);
    }

    private static String trunc(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + ".";
    }

    /** Truncates with an ellipsis to fit maxWidth (approximate: avg char width). */
    private static String clipText(String s, float maxWidth) {
        if (maxWidth <= 20f) return "";
        if (GLUIRenderer.getTextWidth(s) <= maxWidth) return s;
        int n = s.length();
        while (n > 1 && GLUIRenderer.getTextWidth(s.substring(0, n) + "...") > maxWidth)
            n--;
        return s.substring(0, n) + "...";
    }

    private static float[] pctColor(float pct) {
        if (pct >= 50f) return new float[]{0.95f, 0.35f, 0.35f};
        if (pct >= 20f) return new float[]{0.95f, 0.6f, 0.3f};
        if (pct >= 10f) return new float[]{0.9f, 0.85f, 0.4f};
        if (pct >= 5f)  return new float[]{0.55f, 0.85f, 0.55f};
        return new float[]{0.75f, 0.78f, 0.82f};
    }
}
