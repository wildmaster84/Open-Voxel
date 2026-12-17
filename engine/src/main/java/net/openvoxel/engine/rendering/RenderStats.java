package net.openvoxel.engine.rendering;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.List;

public final class RenderStats {

    public static final String[] SEC = {"sky", "drn", "scn", "drw", "trn", "cld", "prt", "mcs"};
    public static final int SKY = 0, DRAIN = 1, SCAN = 2, DRAW = 3, TRANS = 4,
            CLOUDS = 5, PARTICLES = 6, MISC = 7;

    public static final float[] ms = new float[SEC.length];
    public static final float[] emaMs = new float[SEC.length];
    public static float emaTotalMs;
    public static float totalMs;
    public static float gcMs;

    public static int chunksTested, chunksDrawn;
    public static int drawCalls, texBinds, uniIssued, uniSkipped;
    public static int arrayBinds;
    public static int transDraws;
    public static float transDrawMs;
    public static int genQueue, genInvalidated, genBuilt;
    public static int drainUploads;
    public static float drainUpMs;
    public static float drainUpMaxMs, drainDelMaxMs;
    public static float drainMidMs, drainMidMaxMs, drainTailMs, drainTailMaxMs;
    public static float drainMidCpuMs, drainMidCpuMaxMs;
    public static int addCalls;
    public static float drainAddWholeMs, drainAddWholeMaxMs, drainAddResidMaxMs;
    public static float drainCtorMs, drainCtorMaxMs, drainIterResidMaxMs;
    public static float drainUploadWholeMs, drainUploadWholeMaxMs;
    public static float drainBAddMs, drainBAddMaxMs;
    private static final java.lang.management.ThreadMXBean THREAD_MX =
            java.lang.management.ManagementFactory.getThreadMXBean();
    static {
        if (THREAD_MX.isThreadCpuTimeSupported())
            THREAD_MX.setThreadCpuTimeEnabled(true);
    }
    static long threadCpuNow() {
        return THREAD_MX.isCurrentThreadCpuTimeSupported()
                ? THREAD_MX.getCurrentThreadCpuTime() : 0L;
    }
    public static float drainAllocMs, drainAttribMs, drainSubMs;
    public static float drainAllocMaxMs, drainAttribMaxMs, drainSubMaxMs;
    public static float drainCreateMs, drainCopyMs;
    public static float drainCreateMaxMs, drainCopyMaxMs;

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
    public static long worstAge;
    private static long worstCapturedNs;

    private static final List<GarbageCollectorMXBean> GC_BEANS =
            ManagementFactory.getGarbageCollectorMXBeans();
    private static long gcTotalAtFrameStart;

    private RenderStats() {}

    public static void beginFrame() {
        long t = 0;
        for (GarbageCollectorMXBean b : GC_BEANS) t += b.getCollectionTime();
        gcTotalAtFrameStart = t;
        java.util.Arrays.fill(ms, 0f);
        chunksTested = 0; chunksDrawn = 0;
        drawCalls = 0; texBinds = 0; uniIssued = 0; uniSkipped = 0;
        arrayBinds = 0;
        drainUploads = 0;
        drainUpMs = 0;
        drainMidMs = 0; drainMidMaxMs = 0; drainTailMs = 0; drainTailMaxMs = 0;
        drainMidCpuMs = 0; drainMidCpuMaxMs = 0;
        addCalls = 0; drainAddWholeMs = 0; drainAddWholeMaxMs = 0;
        drainAddResidMaxMs = 0; drainCtorMs = 0; drainCtorMaxMs = 0;
        drainIterResidMaxMs = 0;
        drainUploadWholeMs = 0; drainUploadWholeMaxMs = 0;
        drainBAddMs = 0; drainBAddMaxMs = 0;
        drainUpMaxMs = 0; drainDelMaxMs = 0;
        drainAllocMs = 0; drainAttribMs = 0; drainSubMs = 0;
        drainAllocMaxMs = 0; drainAttribMaxMs = 0; drainSubMaxMs = 0;
drainCreateMs = 0; drainCopyMs = 0;
drainCreateMaxMs = 0; drainCopyMaxMs = 0;
        transDraws = 0;
    }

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
            resetWorst();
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
        if (total > thresholdMs) dumpSlowFrame(total);
        dumpSteady();
    }

    private static java.io.PrintWriter logWriter;
    private static long lastFrameDumpNs;
    private static long lastSteadyNs;

    public static void log(String line) {
        try {
            if (logWriter == null) {
                String base = System.getenv("APPDATA");
                java.io.File dir = new java.io.File(base != null ? base
                        : System.getProperty("user.home"), "OpenVoxel");
                dir.mkdirs();
                logWriter = new java.io.PrintWriter(new java.io.FileWriter(
                        new java.io.File(dir, "render-profile.log"), true));
            }
            logWriter.println(System.currentTimeMillis() + " " + line);
            logWriter.flush();
        } catch (Exception e) {
            logWriter = null;
        }
    }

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
          .append(" drainUp=").append(drainUploads).append('/').append(String.format("%.2f", drainUpMs))
          .append(" (max up ").append(String.format("%.2f", drainUpMaxMs))
        .append(" del ").append(String.format("%.2f", drainDelMaxMs))
        .append(" mid ").append(String.format("%.2f", drainMidMaxMs))
        .append(" tail ").append(String.format("%.2f", drainTailMaxMs))
        .append(" midcpu ").append(String.format("%.2f", drainMidCpuMaxMs))
        .append(") ctor=").append(String.format("%.2f", drainCtorMaxMs))
        .append(" ad=").append(addCalls).append('/')
        .append(String.format("%.2f", drainAddResidMaxMs))
        .append(" (whole ").append(String.format("%.2f", drainAddWholeMaxMs))
        .append(" iter ").append(String.format("%.2f", drainIterResidMaxMs))
        .append(" upW ").append(String.format("%.2f", drainUploadWholeMaxMs))
        .append(" bAdd ").append(String.format("%.2f", drainBAddMaxMs)).append(')');
        if (drainUploads > 0) sb.append(" aas=")
                .append(String.format("%.2f", drainAllocMs)).append('/')
                .append(String.format("%.2f", drainAttribMs)).append('/')
                .append(String.format("%.2f", drainSubMs))
                .append(" (max ")
                .append(String.format("%.2f", drainAllocMaxMs)).append('/')
                .append(String.format("%.2f", drainAttribMaxMs)).append('/')
                .append(String.format("%.2f", drainSubMaxMs)).append(')');
        if (drainUploads > 0) sb.append(" cc=")
                .append(String.format("%.2f", drainCreateMs)).append('/')
                .append(String.format("%.2f", drainCopyMs))
                .append(" (max ")
                .append(String.format("%.2f", drainCreateMaxMs)).append('/')
                .append(String.format("%.2f", drainCopyMaxMs)).append(')');
        log(sb.toString());
    }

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

    public static void resetWorst() {
        worstTotal = 0;
        worstAge = 0;
        worstCapturedNs = 0;
    }
}
