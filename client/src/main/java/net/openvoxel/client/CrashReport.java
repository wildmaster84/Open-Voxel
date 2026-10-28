package net.openvoxel.client;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import java.awt.BorderLayout;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;

/**
 * Crash reporting. Install as early as possible in main(); from then on:
 *
 * - stdout/stderr are tee'd into a small ring buffer so a report carries the
 *   log lines leading up to the crash;
 * - every log line is ALSO streamed to logs/latest.log by a background
 *   writer, so even a native crash (segfault, heap corruption) that kills
 *   the JVM instantly leaves the full log on disk;
 * - a heartbeat marker file is rewritten every second with the game state;
 *   a clean JVM exit deletes it. If it's present at boot, the previous run
 *   died uncleanly (native crash / kill) and a dialog shows its last state
 *   and log tail;
 * - any uncaught exception on ANY thread (render, net reader, AWT) builds a
 *   report, writes it to crash-reports/, prints it, and shows a dialog with
 *   copy-to-clipboard + open-folder actions, then exits.
 *
 * Everything is defensive: report generation must never itself throw, and a
 * second crash while reporting just prints and exits. Native (segfault)
 * crashes bypass the JVM entirely — those still land in hs_err_pid*.log.
 */
public final class CrashReport {
    private static final int LOG_RING_LINES = 200;
    private static final int LOG_TAIL_IN_REPORT = 80;
    private static final File LOG_DIR = new File("logs");
    private static final File LATEST_LOG = new File(LOG_DIR, "latest.log");
    private static final File CRASH_DIR = new File("crash-reports");
    private static final File HEARTBEAT = new File(CRASH_DIR, ".running");

    private static final Deque<String> logRing = new ArrayDeque<>();
    private static final java.util.concurrent.BlockingQueue<String> fileQueue =
            new java.util.concurrent.LinkedBlockingQueue<>();
    private static final AtomicBoolean reporting = new AtomicBoolean();
    private static final long installedAt = System.currentTimeMillis();

    private static volatile Supplier<String> stateSupplier = () -> "(no state registered)";
    private static volatile String glInfo = null;

    private CrashReport() {}

    public static void install() {
        boolean previousDied = HEARTBEAT.isFile();
        String previousLog = rotatePreviousLog();
        teeSystemStreams();
        startLogWriter();
        startHeartbeat();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> crash(thread, error));
        if (previousDied) {
            // Native crash (or kill) last run: the in-process handler never
            // fired, so the log file + heartbeat are all we have. Surface
            // them now instead of pretending nothing happened.
            System.err.println("[crash] previous session ended uncleanly (native crash or kill)");
            String marker = readFile(HEARTBEAT, 4096);
            String tail = previousLog == null ? "(no previous log found)"
                    : "Last lines of " + previousLog + ":\n" + tailOfFile(new File(previousLog), LOG_TAIL_IN_REPORT);
            String summary = "The previous Open-Voxel session crashed (native crash or killed process)\n"
                    + "so no in-game crash report could be written.\n\n"
                    + "-- Last heartbeat --\n" + marker + "\n\n-- " + tail + "\n";
            showDialog(summary, new File(CRASH_DIR.getPath()));
        }
    }

    /** Game-state context included in reports. Set once from ClientMain. */
    public static void setStateSupplier(Supplier<String> s) {
        stateSupplier = s;
    }

    /** Call on the render thread at first frame. GL strings only when a GL
     *  context exists — a raw glGetString on the Vulkan (NO_API) window is
     *  a native crash, not a catchable exception. */
    public static void captureGlInfo() {
        try {
            if (net.openvoxel.engine.gfx.GfxFactory.needsGlContext()) {
                glInfo = org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_VENDOR)
                        + " | " + org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_RENDERER)
                        + " | " + org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_VERSION);
            } else {
                net.openvoxel.engine.gfx.Gfx g = net.openvoxel.engine.gfx.Gfx.get();
                glInfo = g.backendName() + " | " + g.deviceName();
            }
        } catch (Throwable t) {
            glInfo = "(unavailable: " + t + ")";
        }
    }

    // ---------- crash path ----------

    private static void crash(Thread thread, Throwable error) {
        if (!reporting.compareAndSet(false, true)) {
            // Crash while reporting: bare minimum, then die.
            error.printStackTrace();
            System.exit(2);
            return;
        }
        String report = buildReport(thread, error);
        File file = writeReport(report);
        System.err.println(report);
        if (file != null) System.err.println("[crash] report written to " + file.getAbsolutePath());
        showDialog(report, file);
        System.exit(1);
    }

    private static String buildReport(Thread thread, Throwable error) {
        StringBuilder sb = new StringBuilder(8192);
        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date());
        sb.append("---- Open-Voxel Crash Report ----\n");
        sb.append("Time: ").append(now).append('\n');
        sb.append("Uptime: ").append((System.currentTimeMillis() - installedAt) / 1000L).append(" s\n");
        appendSafe(sb, "Version: ", () -> {
            net.openvoxel.engine.VoxelEngine e = net.openvoxel.engine.VoxelEngine.getEngine();
            return e == null ? "(engine not created)" : e.getVersion();
        });
        sb.append('\n');

        sb.append("-- Crash --\n");
        sb.append("Thread: ").append(thread.getName())
          .append(" (").append(thread.getClass().getSimpleName()).append(")\n");
        StringWriter sw = new StringWriter();
        error.printStackTrace(new PrintWriter(sw));
        sb.append(sw).append('\n');

        sb.append("-- Game state --\n");
        appendSafe(sb, "", stateSupplier::get);
        sb.append("\n\n");

        sb.append("-- OpenGL --\n");
        sb.append(glInfo == null ? "(not initialized yet)" : glInfo).append("\n\n");

        sb.append("-- System --\n");
        Runtime rt = Runtime.getRuntime();
        sb.append("OS: ").append(System.getProperty("os.name")).append(' ')
          .append(System.getProperty("os.version")).append(' ')
          .append(System.getProperty("os.arch")).append('\n');
        sb.append("Java: ").append(System.getProperty("java.version")).append(" (")
          .append(System.getProperty("java.vendor")).append(")\n");
        sb.append("VM: ").append(System.getProperty("java.vm.name")).append('\n');
        sb.append("CPUs: ").append(rt.availableProcessors()).append('\n');
        sb.append("Memory: used ").append((rt.totalMemory() - rt.freeMemory()) / (1024 * 1024))
          .append(" MB / committed ").append(rt.totalMemory() / (1024 * 1024))
          .append(" MB / max ").append(rt.maxMemory() / (1024 * 1024)).append(" MB\n");
        appendSafe(sb, "JVM args: ", () -> String.join(" ",
                ManagementFactory.getRuntimeMXBean().getInputArguments()));
        sb.append("\n\n");

        sb.append("-- Last log lines --\n");
        String[] lines;
        synchronized (logRing) {
            lines = logRing.toArray(new String[0]);
        }
        int from = Math.max(0, lines.length - LOG_TAIL_IN_REPORT);
        for (int i = from; i < lines.length; i++) sb.append(lines[i]).append('\n');
        if (lines.length == 0) sb.append("(no output captured)\n");
        return sb.toString();
    }

    private static void appendSafe(StringBuilder sb, String label, Supplier<String> s) {
        try {
            sb.append(label).append(s.get());
        } catch (Throwable t) {
            sb.append(label).append("(error reading: ").append(t).append(')');
        }
    }

    private static File writeReport(String report) {
        try {
            File dir = new File("crash-reports");
            if (!dir.isDirectory() && !dir.mkdirs()) return null;
            File f = new File(dir, "crash-" + new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss").format(new Date()) + ".txt");
            Files.write(f.toPath(), report.getBytes(StandardCharsets.UTF_8));
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void showDialog(String report, File file) {
        if (GraphicsEnvironment.isHeadless()) return;
        try {
            final CountDownLatch closed = new CountDownLatch(1);
            // Show on a helper thread: the crashed thread may BE the EDT.
            Thread t = new Thread(() -> {
                try {
                    String path = file != null ? file.getAbsolutePath() : "(could not write report file)";
                    JDialog d = new JDialog((java.awt.Frame) null, "Open-Voxel crashed", true);
                    d.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
                    d.setAlwaysOnTop(true);

                    JTextArea ta = new JTextArea(report, 28, 100);
                    ta.setEditable(false);
                    ta.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
                    ta.setCaretPosition(0);

                    JButton copy = new JButton("Copy to clipboard");
                    copy.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard()
                            .setContents(new StringSelection(report), null));
                    JButton open = new JButton("Open report folder");
                    open.setEnabled(file != null && Desktop.isDesktopSupported());
                    open.addActionListener(e -> {
                        try { Desktop.getDesktop().open(file.getParentFile()); } catch (IOException ignored) {}
                    });
                    JButton quit = new JButton("Quit");
                    quit.addActionListener(e -> d.dispose());

                    JPanel buttons = new JPanel();
                    buttons.add(copy); buttons.add(open); buttons.add(quit);
                    d.getContentPane().add(new JLabel2(path), BorderLayout.NORTH);
                    d.getContentPane().add(new JScrollPane(ta), BorderLayout.CENTER);
                    d.getContentPane().add(buttons, BorderLayout.SOUTH);
                    d.pack();
                    d.setLocationRelativeTo(null);
                    d.addWindowListener(new java.awt.event.WindowAdapter() {
                        @Override public void windowClosed(java.awt.event.WindowEvent e) { closed.countDown(); }
                    });
                    d.setVisible(true); // modal: returns on dispose
                } catch (Throwable t2) {
                    closed.countDown();
                }
            }, "crash-dialog");
            t.setDaemon(false);
            t.start();
            closed.await();
        } catch (Throwable ignored) {
            // Dialog failed; report is already on stderr + disk.
        }
    }

    /** Tiny label without pulling in more imports at call sites. */
    private static final class JLabel2 extends javax.swing.JLabel {
        JLabel2(String text) {
            super(" Report saved to: " + text + " ");
            setBorder(javax.swing.BorderFactory.createEmptyBorder(6, 6, 6, 6));
        }
    }

    // ---------- log tee ----------

    private static void teeSystemStreams() {
        PrintStream out = System.out, err = System.err;
        System.setOut(new PrintStream(new TeeStream(out), true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(new TeeStream(err), true, StandardCharsets.UTF_8));
    }

    /** Renames the previous session's latest.log aside; returns its new path, or null. */
    private static String rotatePreviousLog() {
        try {
            if (!LATEST_LOG.isFile()) return null;
            if (!LOG_DIR.isDirectory() && !LOG_DIR.mkdirs()) return null;
            File aside = new File(LOG_DIR, "session-"
                    + new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss").format(new Date(LATEST_LOG.lastModified())) + ".log");
            // May fail if a zombie process still holds the file — non-fatal.
            return LATEST_LOG.renameTo(aside) ? aside.getPath() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Batches queued lines into latest.log; flushes often enough that a
     *  native crash loses at most a fraction of a second of output. */
    private static void startLogWriter() {
        Thread t = new Thread(() -> {
            try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(
                    LATEST_LOG.toPath(), StandardCharsets.UTF_8))) {
                while (true) {
                    String line = fileQueue.take();
                    w.println(line);
                    // Drain whatever piled up, then flush the batch.
                    java.util.List<String> batch = new java.util.ArrayList<>();
                    fileQueue.drainTo(batch);
                    for (String s : batch) w.println(s);
                    w.flush();
                }
            } catch (Throwable t2) {
                return; // disk trouble must never take the game down
            }
        }, "crash-log-writer");
        t.setDaemon(true);
        t.start();
    }

    /** Rewrites the heartbeat marker once a second; a JVM shutdown hook
     *  deletes it, so surviving to next boot means "previous run died". */
    private static void startHeartbeat() {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            HEARTBEAT.delete();
        }, "crash-heartbeat-cleanup"));
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    if (!CRASH_DIR.isDirectory()) CRASH_DIR.mkdirs();
                    String state;
                    try { state = stateSupplier.get(); } catch (Throwable st) { state = "(state error)"; }
                    Files.write(HEARTBEAT.toPath(), (
                            "Time: " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()) + "\n"
                            + "Uptime: " + (System.currentTimeMillis() - installedAt) / 1000L + " s\n"
                            + state + "\n").getBytes(StandardCharsets.UTF_8));
                    Thread.sleep(1000);
                } catch (InterruptedException ie) {
                    return;
                } catch (Throwable ignored) {
                    try { Thread.sleep(1000); } catch (InterruptedException ie) { return; }
                }
            }
        }, "crash-heartbeat");
        t.setDaemon(true);
        t.start();
    }

    private static String readFile(File f, int maxBytes) {
        try {
            byte[] b = Files.readAllBytes(f.toPath());
            if (b.length > maxBytes) b = java.util.Arrays.copyOf(b, maxBytes);
            return new String(b, StandardCharsets.UTF_8).trim();
        } catch (Throwable t) {
            return "(unreadable)";
        }
    }

    private static String tailOfFile(File f, int maxLines) {
        try {
            java.util.List<String> all = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
            int from = Math.max(0, all.size() - maxLines);
            return String.join("\n", all.subList(from, all.size()));
        } catch (Throwable t) {
            return "(unreadable: " + t + ")";
        }
    }

    /** Pass-through stream that also pushes completed lines into the ring. */
    private static final class TeeStream extends OutputStream {
        private final OutputStream delegate;
        private final StringBuilder line = new StringBuilder(256);

        TeeStream(OutputStream delegate) { this.delegate = delegate; }

        @Override public void write(int b) throws IOException {
            delegate.write(b);
            if (b == '\n') flushLine(); else append((char) (b & 0xFF));
        }

        @Override public void write(byte[] buf, int off, int len) throws IOException {
            delegate.write(buf, off, len);
            for (int i = off; i < off + len; i++) {
                if (buf[i] == '\n') flushLine(); else append((char) (buf[i] & 0xFF));
            }
        }

        private void append(char c) {
            if (line.length() < 512) line.append(c); // cap pathological lines
        }

        private void flushLine() {
            String s = line.toString();
            synchronized (logRing) {
                logRing.addLast(s);
                while (logRing.size() > LOG_RING_LINES) logRing.removeFirst();
            }
            fileQueue.offer(s); // unbounded queue; writer thread drains to latest.log
            line.setLength(0);
        }

        @Override public void flush() throws IOException { delegate.flush(); }
    }
}
