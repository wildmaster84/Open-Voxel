package net.openvoxel.engine.rendering;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.List;

/**
 * Per-frame render-phase profiler (diagnostic). Renderer.render() records
 * section timings + GL-call counters here once per frame; DebugOverlay prints
 * the smoothed breakdown and — the important part — a snapshot of the WORST
 * frame above a threshold, so a 3-4ms spike can be attributed instead of
 * averaged away.
 *
 * Written and read on the render thread only (DebugOverlay.render runs after
 * Renderer.render in the same frame), so no synchronization is needed.
 */
public final class RenderStats {

    /** Section order for the ms arrays. */
    public static final String[] SEC = {"sky", "drn", "scn", "drw", "trn", "cld", "prt", "mcs"};
    public static final int SKY = 0, DRAIN = 1, SCAN = 2, DRAW = 3, TRANS = 4,
            CLOUDS = 5, PARTICLES = 6, MISC = 7;

    // ---- per-frame section times (ms), written by Renderer ----
    public static final float[] ms = new float[SEC.length];
    /** Smoothed (EMA 0.15) section times for the steady-state line. */
    public static final float[] emaMs = new float[SEC.length];
    /** Last frame's total render() time (ms). */
    public static float totalMs;
    /** GC pause time during the last frame (ms). */
    public static float gcMs;

    // ---- per-frame counters ----
    public static int chunksTested, chunksDrawn;
    public static int drawCalls, texBinds, uniIssued, uniSkipped;
    /** Translucent-pass draw calls, and CPU time spent inside the trans pass
     *  draw/sweep calls (ms). High transDrawMs with low transDraws = GPU
     *  backpressure (CPU blocked in glDrawArrays); high both = call volume. */
    public static int transDraws;
    public static float transDrawMs;
    /** Generation-side queue state at drain time. */
    public static int genQueue, genInvalidated, genBuilt;

    // ---- worst-frame capture (threshold in ms) ----
    public static float thresholdMs = 3.0f;
    public static float worstTotal;
    public static final float[] worstSecs = new float[SEC.length];
    public static int worstChunksTested, worstChunksDrawn, worstDrawCalls;
    public static int worstTexBinds, worstUniIssued, worstUniSkipped;
    public static int worstTransDraws;
    public static float worstTransDrawMs;
    public static float worstGcMs;
    public static int worstGenQueue, worstGenInvalidated, worstGenBuilt;
    /** Frames since the worst frame was captured (for staleness). */
    public static long worstAge;

    private static final List<GarbageCollectorMXBean> GC_BEANS =
            ManagementFactory.getGarbageCollectorMXBeans();
    private static long gcTotalAtFrameStart;

    private RenderStats() {}

    /** Call at the top of Renderer.render(): latches GC counters. */
    public static void beginFrame() {
        long t = 0;
        for (GarbageCollectorMXBean b : GC_BEANS) t += b.getCollectionTime();
        gcTotalAtFrameStart = t;
        chunksTested = 0; chunksDrawn = 0;
        drawCalls = 0; texBinds = 0; uniIssued = 0; uniSkipped = 0;
        transDraws = 0;
    }

    /** Call at the end of Renderer.render(): smooths, computes GC delta,
     *  and captures the frame if it beat the threshold. */
    public static void endFrame() {
        long t = 0;
        for (GarbageCollectorMXBean b : GC_BEANS) t += b.getCollectionTime();
        gcMs = Math.max(0f, (t - gcTotalAtFrameStart));

        float total = 0;
        for (int i = 0; i < SEC.length; i++) {
            emaMs[i] += (ms[i] - emaMs[i]) * 0.15f;
            total += ms[i];
        }
        totalMs = total;

        worstAge++;
        if (total > thresholdMs && total > worstTotal) {
            worstTotal = total;
            System.arraycopy(ms, 0, worstSecs, 0, SEC.length);
            worstChunksTested = chunksTested; worstChunksDrawn = chunksDrawn;
            worstDrawCalls = drawCalls; worstTexBinds = texBinds;
            worstUniIssued = uniIssued; worstUniSkipped = uniSkipped;
            worstTransDraws = transDraws; worstTransDrawMs = transDrawMs;
            worstGcMs = gcMs;
            worstGenQueue = genQueue; worstGenInvalidated = genInvalidated;
            worstGenBuilt = genBuilt;
            worstAge = 0;
        }
    }

    /** Reset the worst-frame capture (e.g. after a scenario change). */
    public static void resetWorst() {
        worstTotal = 0;
        worstAge = 0;
    }
}
