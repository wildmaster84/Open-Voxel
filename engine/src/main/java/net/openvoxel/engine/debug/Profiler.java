package net.openvoxel.engine.debug;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Sampling call-stack profiler (spark-style): a daemon thread samples every
 * other thread's stack at a fixed interval into a rolling buffer; snapshots
 * aggregate a time window into per-thread call trees of Class.method nodes
 * with total/self sample counts.
 *
 * Always-on while started (default 5 ms interval) — the buffer keeps the
 * last 150 s, so opening the UI after a spike still shows it. snapshot()
 * is safe from any thread; the UI runs it on a background executor so
 * aggregation never hitches the render thread. Times are sample counts x
 * the interval — an approximation, like every sampling profiler.
 */
public final class Profiler {
    private static final int MAX_SAMPLES = 60_000;
    private static final long BUFFER_NANOS = 150_000_000_000L; // 150 s

    private static final class Sample {
        final long time;
        final String thread;
        final StackTraceElement[] stack;
        Sample(long t, String th, StackTraceElement[] s) {
            time = t; thread = th; stack = s;
        }
    }
    private static final ArrayDeque<Sample> BUFFER = new ArrayDeque<>();

    // 10ms: each sample is a global safepoint on JDK 11 (all-stack walk), so
    // a 5ms interval put a multi-ms pause in the game every 5ms while the
    // profiler screen was open — the tool distorted what it measured.
    private static volatile int intervalMs = 10;
    private static volatile boolean running;
    private static Thread sampler;

    private Profiler() {}

    public static synchronized void start() {
        if (running) return;
        running = true;
        sampler = new Thread(Profiler::sampleLoop, "profiler-sampler");
        sampler.setDaemon(true);
        sampler.setPriority(Thread.MIN_PRIORITY + 1);
        sampler.start();
        System.out.println("[profiler] sampling every " + intervalMs + " ms");
    }

    public static synchronized void stop() {
        running = false;
        sampler = null;
        synchronized (BUFFER) { BUFFER.clear(); }
    }

    public static boolean isRunning() { return running; }
    public static void setIntervalMs(int ms) { intervalMs = Math.max(1, ms); }
    public static int getIntervalMs() { return intervalMs; }

    private static void sampleLoop() {
        while (running) {
            long t0 = System.nanoTime();
            try {
                Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
                for (Map.Entry<Thread, StackTraceElement[]> e : all.entrySet()) {
                    StackTraceElement[] st = e.getValue();
                    if (st.length == 0) continue;
                    Thread th = e.getKey();
                    if (th == Thread.currentThread()) continue;
                    synchronized (BUFFER) {
                        BUFFER.addLast(new Sample(t0, th.getName(), st));
                    }
                }
                synchronized (BUFFER) {
                    long cutoff = t0 - BUFFER_NANOS;
                    while (!BUFFER.isEmpty() && BUFFER.peekFirst().time < cutoff)
                        BUFFER.pollFirst();
                    while (BUFFER.size() > MAX_SAMPLES) BUFFER.pollFirst();
                }
            } catch (Throwable ignored) {
                // Never let the profiler take the game down.
            }
            long sleepMs = intervalMs - (System.nanoTime() - t0) / 1_000_000;
            try {
                Thread.sleep(Math.max(1, sleepMs));
            } catch (InterruptedException ie) {
                return;
            }
        }
    }

    // ------------------------------------------------------------------
    // Aggregation
    // ------------------------------------------------------------------

    /** One frame in a call tree. Children are keyed by frame name. */
    public static final class Node {
        public final String frame;
        public final Node parent;
        public final int depth;
        /** Parent-chain key — stable identity for expand/collapse state. */
        public final String path;
        long total, self;
        final Map<String, Node> children = new HashMap<>();
        Node(String frame, Node parent, int depth, String path) {
            this.frame = frame; this.parent = parent;
            this.depth = depth; this.path = path;
        }
        public long total() { return total; }
        public long self() { return self; }
        public Map<String, Node> children() { return children; }
    }

    /** One thread's aggregated tree for the window. */
    public static final class ThreadView {
        public final String name;
        public final long samples;
        public final Node root;      // synthetic root (depth -1)
        ThreadView(String name, long samples, Node root) {
            this.name = name; this.samples = samples; this.root = root;
        }
    }

    public static final class Snapshot {
        public final List<ThreadView> threads;   // sorted, busiest first
        public final int intervalMs;
        public final long windowNanos;          // actual span covered
        public final long sampleCount;
        Snapshot(List<ThreadView> threads, int intervalMs,
                 long windowNanos, long sampleCount) {
            this.threads = threads; this.intervalMs = intervalMs;
            this.windowNanos = windowNanos; this.sampleCount = sampleCount;
        }
    }

    /**
     * Aggregate the last {@code windowMs} into per-thread call trees.
     * Thread-safe; moderately expensive (run off the render thread).
     */
    public static Snapshot snapshot(long windowMs) {
        long cutoff = System.nanoTime() - windowMs * 1_000_000L;
        List<Sample> snap;
        synchronized (BUFFER) {
            snap = new ArrayList<>(BUFFER.size());
            for (Sample s : BUFFER)
                if (s.time >= cutoff) snap.add(s);
        }
        if (snap.isEmpty()) {
            return new Snapshot(new ArrayList<>(), intervalMs, 0, 0);
        }

        Map<String, List<Sample>> byThread = new HashMap<>();
        long first = Long.MAX_VALUE, last = 0;
        for (Sample s : snap) {
            byThread.computeIfAbsent(s.thread, k -> new ArrayList<>()).add(s);
            if (s.time < first) first = s.time;
            if (s.time > last) last = s.time;
        }

        List<ThreadView> views = new ArrayList<>(byThread.size());
        for (Map.Entry<String, List<Sample>> e : byThread.entrySet()) {
            Node root = new Node(e.getKey(), null, -1, e.getKey());
            long count = 0;
            for (Sample s : e.getValue()) {
                count++;
                Node node = root;
                StackTraceElement[] st = s.stack;
                // Walk bottom-up: stack[len-1] is the deepest caller,
                // stack[0] is the leaf (where the thread is right now).
                for (int i = st.length - 1; i >= 0; i--) {
                    String frame = frameName(st[i]);
                    Node child = node.children.get(frame);
                    if (child == null) {
                        child = new Node(frame, node, node.depth + 1,
                                node.path + "|" + frame);
                        node.children.put(frame, child);
                    }
                    child.total++;
                    node = child;
                }
                node.self++;
            }
            views.add(new ThreadView(e.getKey(), count, root));
        }
        views.sort((a, b) -> Long.compare(b.samples, a.samples));
        return new Snapshot(views, intervalMs, last - first, snap.size());
    }

    /** "ClassSimpleName.method" (packages dropped — they only add noise). */
    private static String frameName(StackTraceElement e) {
        String cn = e.getClassName();
        int dot = cn.lastIndexOf('.');
        if (dot >= 0) cn = cn.substring(dot + 1);
        return cn + "." + e.getMethodName();
    }
}
