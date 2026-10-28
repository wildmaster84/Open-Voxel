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
    /** EMA of total render() time — the steady-state log line's headline. */
    public static float emaTotalMs;
    /** Last frame's total render() time (ms). */
    public static float totalMs;
    /** GC pause time during the last frame (ms). */
    public static float gcMs;

    // ---- per-frame counters ----
    public static int chunksTested, chunksDrawn;
    public static int drawCalls, texBinds, uniIssued, uniSkipped;
    /** GL_TEXTURE_2D_ARRAY binds that actually hit GL (cache misses). */
    public static int arrayBinds;
    /** Translucent-pass draw calls, and CPU time spent inside the trans pass
     *  draw/sweep calls (ms). High transDrawMs with low transDraws = GPU
     *  backpressure (CPU blocked in glDrawArrays); high both = call volume. */
    public static int transDraws;
    public static float transDrawMs;
    /** Generation-side queue state at drain time. */
    public static int genQueue, genInvalidated, genBuilt;
    /** Drain detail: meshes uploaded this frame and CPU ms inside the
     *  mesh-build+GL-upload portion of the drain loop. */
    public static int drainUploads;
    public static float drainUpMs;

    // ---- worst-frame capture (threshold in ms) ----
    public static float thresholdMs = 3.0f;
    public static float worstTotal;
    public static final float[] worstSecs = new float[SEC.length];
    public static int worstChunksTested, worstChunksDrawn, worstDrawCalls;
    public static int worstTexBinds, worstUniIssued, worstUniSkipped;
    public static int worstArrayBinds;
    public static int worstTransDraws;
    public static float worstTransDrawMs;
    public static float worstGcMs;
    public static int worstGenQueue, worstGenInvalidated, worstGenBuilt;
    /** Frames since the worst frame was captured (for staleness). */
    public static long worstAge;
    /** Nano timestamp of the capture; the worst frame EXPIRES after 10s so
     *  the world-join hitch doesn't own the slot forever. */
    private static long worstCapturedNs;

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
        arrayBinds = 0;
        drainUploads = 0;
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
        emaTotalMs += (total - emaTotalMs) * 0.15f;
        totalMs = total;

        worstAge++;
        if (worstCapturedNs != 0 && System.nanoTime() - worstCapturedNs > 10_000_000_000L) {
            resetWorst(); // rolling window: join-time hitches expire
        }
        if (total > thresholdMs && total > worstTotal) {
            worstTotal = total;
            System.arraycopy(ms, 0, worstSecs, 0, SEC.length);
            worstChunksTested = chunksTested; worstChunksDrawn = chunksDrawn;
            worstDrawCalls = drawCalls; worstTexBinds = texBinds;
            worstArrayBinds = arrayBinds;
            worstUniIssued = uniIssued; worstUniSkipped = uniSkipped;
            worstTransDraws = transDraws; worstTransDrawMs = transDrawMs;
            worstGcMs = gcMs;
            worstGenQueue = genQueue; worstGenInvalidated = genInvalidated;
            worstGenBuilt = genBuilt;
            worstAge = 0;
            worstCapturedNs = System.nanoTime();
        }
        if (total > thresholdMs) dumpSlowFrame(total); // rate-limited file log
        dumpSteady(); // one line every 5s regardless of frame speed
    }

    // ---- slow-frame / event logging to a file the developer can read ----
    private static java.io.PrintWriter logWriter;
    private static long lastFrameDumpNs;
    private static long lastSteadyNs;

    /** Appends one timestamped line to %APPDATA%\OpenVoxel\render-profile.log
     *  (best-effort; IO failures disable logging silently). */
    public static void log(String line) {
        try {
            if (logWriter == null) {
                String base = System.getenv("APPDATA");
                java.io.File dir = new java.io.File(base != null ? base
                        : System.getProperty("user.home"), "OpenVoxel");
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                logWriter = new java.io.PrintWriter(new java.io.FileWriter(
                        new java.io.File(dir, "render-profile.log"), true));
            }
            logWriter.println(System.currentTimeMillis() + " " + line);
            logWriter.flush();
        } catch (Exception e) {
            logWriter = null; // disable rather than spam the console
        }
    }

    /** One line per slow frame, max ~4/sec, so bursts leave a readable trace. */
    private static void dumpSlowFrame(float total) {
        long now = System.nanoTime();
        if (now - lastFrameDumpNs < 250_000_000L) return;
        lastFrameDumpNs = now;
        StringBuilder sb = new StringBuilder(160);
        sb.append("SLOW total=").append(String.format("%.2f", total));
        for (int i = 0; i < SEC.length; i++) {
            if (ms[i] >= 0.05f) sb.append(' ').append(SEC[i])
                    .append('=').append(String.format("%.2f", ms[i]));
        }
        sb.append(" gc=").append(String.format("%.1f", gcMs))
          .append(" draws=").append(drawCalls).append(" texBinds=").append(texBinds)
          .append(" arrayBinds=").append(arrayBinds)
          .append(" uni=").append(uniIssued).append('/').append(uniSkipped)
          .append(" trans=").append(transDraws).append('/').append(String.format("%.2f", transDrawMs))
          .append(" chunks=").append(chunksDrawn).append('/').append(chunksTested)
          .append(" gen=").append(genQueue).append('/').append(genInvalidated).append('/').append(genBuilt)
          .append(" drainUp=").append(drainUploads).append('/').append(String.format("%.2f", drainUpMs));
        log(sb.toString());
    }

    /** One line every 5 seconds with the EMA breakdown — shows where the
     *  steady-state frame time sits even when nothing crosses the slow
     *  threshold (e.g. one backend running 0.25ms/frame slower than another). */
    private static void dumpSteady() {
        long now = System.nanoTime();
        if (now - lastSteadyNs < 5_000_000_000L) return;
        lastSteadyNs = now;
        StringBuilder sb = new StringBuilder(128);
        sb.append("STEADY rend=").append(String.format("%.2f", emaTotalMs));
        for (int i = 0; i < SEC.length; i++) {
            if (emaMs[i] >= 0.02f) sb.append(' ').append(SEC[i])
                    .append('=').append(String.format("%.2f", emaMs[i]));
        }
        sb.append(" draws=").append(drawCalls).append(" trans=").append(transDraws)
          .append(" chunks=").append(chunksDrawn).append('/').append(chunksTested);
        log(sb.toString());
    }

    /** Reset the worst-frame capture (e.g. after a scenario change). */
    public static void resetWorst() {
        worstTotal = 0;
        worstAge = 0;
        worstCapturedNs = 0;
    }
}
