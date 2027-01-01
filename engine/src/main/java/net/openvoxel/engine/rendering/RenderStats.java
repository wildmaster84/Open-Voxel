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

    public static long meshResidentBytes,meshBudgetBytes;
    public static int meshRadius,meshRequestedRadius;
    public static int chunksTested, chunksDrawn, chunksOccluded, occlusionCoverage;
    public static int regionsTested, regionsDrawn, buildProbes;
    public static boolean visibilityRebuilt;
    private static final boolean PROFILE = Boolean.getBoolean("openvoxel.renderProfile");
    public static boolean detailedProfiling() {
        return PROFILE || net.openvoxel.engine.ui.DebugOverlay.isVisible();
    }
    private static long lastGcSampleNs;
    private static long lastGcTotal;
    /** Vertices submitted this frame (all passes). */
    public static long frameVerts;
    /** Vertices per pass: opaque / cutout / translucent. */
    public static long frameVertsOpaque, frameVertsCutout, frameVertsTrans;
    public static int scanCandidates;
    public static float scanPass1Ms, scanBuildMs;
    public static float scanMeshMs, scanLookupMs, scanFrustumMs;
    public static int drawCalls, texBinds, uniIssued, uniSkipped;
    public static int arrayBinds;
    public static int transDraws;
    /** Batched multi-draw calls issued this frame (0 = backend fell back). */
    public static int multiDrawCalls;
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
        if (PROFILE && THREAD_MX.isThreadCpuTimeSupported())
            THREAD_MX.setThreadCpuTimeEnabled(true);
    }
    static long threadCpuNow() {
        return PROFILE && THREAD_MX.isCurrentThreadCpuTimeSupported()
                ? THREAD_MX.getCurrentThreadCpuTime() : 0L;
    }
    public static float drainAllocMs, drainAttribMs, drainSubMs;
    public static float drainFenceMs;
    /** Last measured wall-clock frame time (ms), set by the engine loop. */
    public static float frameMs;
    /** Per-frame phase split from the engine loop (ms): render, ui, tick, swap. */
    public static float phaseRender, phaseUi, phaseTick, phaseSwap;
    public static float drainAllocMaxMs, drainAttribMaxMs, drainSubMaxMs;
    public static float drainFlushMs, drainFlushMaxMs;
    public static float drainLegAllocMs, drainLegSubMs;
    public static long drainBytes;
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
        // JMX GC counters were queried twice per rendered frame. Sample at
        // most once per second; never query them on the steady hot loop.
        long now = System.nanoTime();
        if (now - lastGcSampleNs >= 1_000_000_000L) {
            long total = 0;
            for (GarbageCollectorMXBean bean : GC_BEANS) total += Math.max(0L, bean.getCollectionTime());
            gcMs = lastGcSampleNs == 0 ? 0f : Math.max(0L, total - lastGcTotal);
            lastGcTotal = total; lastGcSampleNs = now;
        }
        java.util.Arrays.fill(ms, 0f);
        chunksTested = 0; chunksDrawn = 0; chunksOccluded = 0; occlusionCoverage = 0;
        regionsTested = regionsDrawn = buildProbes = scanCandidates = 0;
        visibilityRebuilt = false; scanPass1Ms = scanBuildMs = 0;
        genInvalidated = 0;
        frameVerts = 0;
        frameVertsOpaque = 0; frameVertsCutout = 0; frameVertsTrans = 0;
        scanMeshMs = 0; scanLookupMs = 0; scanFrustumMs = 0;
        drawCalls = 0; texBinds = 0; uniIssued = 0; uniSkipped = 0;
        multiDrawCalls = 0;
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
    drainFenceMs = 0;
        drainAllocMaxMs = 0; drainAttribMaxMs = 0; drainSubMaxMs = 0;
    drainFlushMs = 0; drainFlushMaxMs = 0;
drainCreateMs = 0; drainCopyMs = 0;
drainCreateMaxMs = 0; drainCopyMaxMs = 0;
        transDraws = 0; transDrawMs = 0;
        drainBytes = 0; drainLegAllocMs = 0; drainLegSubMs = 0;
    }

    public static void endFrame() {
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
        if (detailedProfiling()) {
            if (total > thresholdMs) dumpSlowFrame(total);
            dumpSteady();
        }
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
        sb.append(" draws=").append(drawCalls).append(" md=").append(multiDrawCalls)
        .append(" trans=").append(transDraws)
          .append(" chunks=").append(chunksDrawn).append('/').append(chunksTested);
        sb.append(" cand=").append(scanCandidates).append(" probes=").append(buildProbes)
          .append(" regions=").append(regionsDrawn).append('/').append(regionsTested)
          .append(" cached=").append(!visibilityRebuilt)
          .append(" occluded=").append(chunksOccluded).append(" coverage=").append(occlusionCoverage)
          .append(" meshMB=").append(meshResidentBytes>>20).append("/").append(meshBudgetBytes>>20)
          .append(" meshRadius=").append(meshRadius).append("/").append(meshRequestedRadius);
        sb.append(" p1=").append(String.format("%.2f", scanPass1Ms))
            .append(" pb=").append(String.format("%.2f", scanBuildMs))
            .append(" built=").append(genBuilt).append(" up=").append(drainUploads);
    sb.append(" fps=").append(String.format("%.0f",
        frameMs > 0.01f ? 1000f / frameMs : 0f));
    sb.append(" verts=").append(frameVerts / 1000).append('k');
    sb.append(" vo=").append(frameVertsOpaque / 1000).append('k')
      .append(" vc=").append(frameVertsCutout / 1000).append('k')
      .append(" vt=").append(frameVertsTrans / 1000).append('k');
    sb.append(" phR=").append(String.format("%.2f", phaseRender))
      .append(" phU=").append(String.format("%.2f", phaseUi))
      .append(" phT=").append(String.format("%.2f", phaseTick))
      .append(" phS=").append(String.format("%.2f", phaseSwap));
        log(sb.toString());
    }

    public static void resetWorst() {
        worstTotal = 0;
        worstAge = 0;
        worstCapturedNs = 0;
    }
}
