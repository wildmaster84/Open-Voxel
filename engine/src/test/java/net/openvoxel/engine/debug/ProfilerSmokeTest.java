package net.openvoxel.engine.debug;

import java.util.List;

/** Manual smoke test: run via classpath (see SoundSmokeTest). */
public final class ProfilerSmokeTest {
    public static void main(String[] args) throws Exception {
        Profiler.start();
        Profiler.setIntervalMs(1);

        Thread busy = new Thread(() -> {
            long end = System.nanoTime() + 3_000_000_000L;
            int i = 0;
            while (System.nanoTime() < end) {
                level1(i);
                i++;
            }
        }, "busy-worker");
        busy.setDaemon(true);
        busy.start();

        Thread.sleep(800);
        Profiler.Snapshot s = Profiler.snapshot(500);

        System.out.println("[test] threads in snapshot: " + s.threads.size());
        boolean foundBusy = false, foundSelfTime = false;
        for (Profiler.ThreadView tv : s.threads) {
            System.out.println("[test] thread " + tv.name + " samples=" + tv.samples);
            if (!tv.name.equals("busy-worker")) continue;
            foundBusy = true;
            for (Profiler.Node n : tv.root.children().values()) {
                print(n, 0);
                if (anyLeafWithSelf(n)) foundSelfTime = true;
            }
        }
        // Note: level1/2/3 may be absent — the JIT fully inlines trivial
        // methods, so the JVM stack trace doesn't contain them. The tree
        // must attribute what the JVM reports, nothing more.
        System.out.println("[test] busy-worker seen: " + foundBusy
                + ", leaf self-time attributed: " + foundSelfTime);
        if (!foundBusy || !foundSelfTime) {
            System.out.println("[test] FAILED");
            System.exit(1);
        }
        System.out.println("[test] OK");
    }

    static void level1(int i) { level2(i); }
    static void level2(int i) { level3(i); }
    static void level3(int i) { if ((i & 0xFFFFFF) == 0xFFFFFF) System.out.print(""); }

    static boolean anyLeafWithSelf(Profiler.Node n) {
        if (n.children().isEmpty()) return n.self() > 0;
        for (Profiler.Node c : n.children().values())
            if (anyLeafWithSelf(c)) return true;
        return false;
    }

    static void print(Profiler.Node n, int depth) {
        System.out.printf("[tree] %s%s total=%d self=%d%n",
                "  ".repeat(depth), n.frame, n.total(), n.self());
        for (Profiler.Node c : n.children().values()) print(c, depth + 1);
    }
}
