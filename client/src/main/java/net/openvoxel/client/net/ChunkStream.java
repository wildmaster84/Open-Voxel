package net.openvoxel.client.net;

import net.openvoxel.engine.net.ChunkCodec;
import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.net.packet.BlockUpdatePacket;
import net.openvoxel.engine.net.packet.Packets;
import net.openvoxel.engine.world.Chunk;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Ordered world stream. The reader stages compressed wire frames; a single
 * decoder prepares compact chunk storage; only the game thread publishes it.
 * The two bounded stages never hold an unbounded number of 1 MiB state arrays.
 */
final class ChunkStream implements AutoCloseable {
    private static final int MIB = 1 << 20;
    private static final int MAX_RAW = ChunkCodec.N * Long.BYTES + 1024;
    private static final int HEADER = 1 + 4 * 4;
    private static final int MAX_COMPRESSED = MAX_RAW + 65536;
    private static final int MAX_FRAMES = 65536;
    private static final int PREPARED_LIMIT = 32;

    interface Sink {
        void chunk(Chunk prepared);
        void block(int x, int y, int z, long state);
    }

    private static final class Edit {
        final Chunk chunk;
        final BlockUpdatePacket block;
        final long received;
        Edit(Chunk chunk, BlockUpdatePacket block, long received) {
            this.chunk = chunk; this.block = block; this.received = received;
        }
        void apply(Sink sink) {
            if (chunk != null) sink.chunk(chunk);
            else sink.block(block.x, block.y, block.z, block.state);
        }
    }

    private static final class Frame {
        byte[] data;
        final int size;
        final long diskOffset, received;
        Frame(byte[] data, int size, long diskOffset, long received) {
            this.data = data; this.size = size; this.diskOffset = diskOffset; this.received = received;
        }
    }

    private final Object lock = new Object();
    private final ArrayDeque<Frame> waiting = new ArrayDeque<>();
    private final ArrayBlockingQueue<Edit> ready;
    private final long memoryLimit, diskLimit;
    private final int frameLimit;
    private final Consumer<IOException> failure;
    private final Thread decoder;
    private volatile boolean closed;
    private long memoryBytes, diskBytes, diskTail;
    private long backpressureCount, backpressureNanos;
    private volatile long lastAppliedAgeNanos;
    private boolean spillDisabled;
    private RandomAccessFile spool;
    private Path spoolPath;

    ChunkStream(Consumer<IOException> failure) {
        // Limit extra heap on smaller JVMs; spill larger bursts to a bounded,
        // temporary ring file instead of blocking TCP or accumulating raw arrays.
        this(Math.max(4L*MIB, Math.min(64L*MIB, Runtime.getRuntime().maxMemory()/32)),
                512L*MIB, MAX_FRAMES, PREPARED_LIMIT, failure);
    }

    ChunkStream(long memoryLimit, long diskLimit, int frameLimit, int preparedLimit,
                Consumer<IOException> failure) {
        if (memoryLimit < 1 || diskLimit < 0 || frameLimit < 1 || preparedLimit < 1)
            throw new IllegalArgumentException("invalid chunk stream limits");
        this.memoryLimit = memoryLimit; this.diskLimit = diskLimit; this.frameLimit = frameLimit;
        this.ready = new ArrayBlockingQueue<>(preparedLimit);
        this.failure = failure;
        decoder = new Thread(this::decodeLoop, "net-chunk-decoder");
        decoder.setDaemon(true);
        decoder.start();
    }

    /** Only CHUNK and BLOCK_UPDATE are ordered here; PONG/control packets
     * remain on the socket reader. The full wire frame is already owned by us. */
    void enqueue(byte[] frame) throws IOException {
        if (frame == null || frame.length == 0) throw new IOException("empty world frame");
        if ((frame[0] & 255) == Protocol.CHUNK) validateChunk(frame);
        else if ((frame[0] & 255) != Protocol.BLOCK_UPDATE) throw new IOException("unexpected world frame");
        long received = System.nanoTime();
        long waitStart = 0;
        synchronized (lock) {
            try {
                for (;;) {
                    if (closed) throw new IOException("chunk stream closed");
                    if (waiting.size() < frameLimit) {
                        // At least one frame can be buffered even with very small
                        // test limits or an unusually large valid chunk frame.
                        if (memoryBytes + frame.length <= memoryLimit || memoryBytes == 0) {
                            waiting.addLast(new Frame(frame, frame.length, -1, received));
                            memoryBytes += frame.length;
                            lock.notifyAll();
                            return;
                        }
                        if (!spillDisabled && frame.length <= diskLimit - diskBytes) {
                            try {
                                ensureSpool();
                                long offset = diskTail;
                                writeSpool(frame, offset);
                                diskTail = (diskTail + frame.length) % diskLimit;
                                diskBytes += frame.length;
                                waiting.addLast(new Frame(null, frame.length, offset, received));
                                lock.notifyAll();
                                return;
                            } catch (IOException | SecurityException e) {
                                // Existing on-disk frames remain readable. Do not
                                // discard them or accept unbounded heap growth.
                                spillDisabled = true;
                                System.err.println("[net] chunk spill unavailable; using bounded TCP backpressure: " + e);
                            }
                        }
                    }
                    if (waitStart == 0) { waitStart = System.nanoTime(); backpressureCount++; }
                    lock.wait();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("chunk stream interrupted", e);
            } finally {
                if (waitStart != 0) backpressureNanos += System.nanoTime() - waitStart;
            }
        }
    }

    private static void validateChunk(byte[] frame) throws IOException {
        if (frame.length < HEADER) throw new IOException("short CHUNK header");
        ByteBuffer b = ByteBuffer.wrap(frame);
        int raw = b.getInt(9), compressed = b.getInt(13);
        if (raw < 1 || raw > MAX_RAW || compressed < 1 || compressed > MAX_COMPRESSED
                || compressed != frame.length - HEADER)
            throw new IOException("invalid CHUNK lengths: " + raw + "/" + compressed);
    }

    private void ensureSpool() throws IOException {
        if (spool != null) return;
        spoolPath = Files.createTempFile("openvoxel-chunks-", ".tmp");
        try {
            spool = new RandomAccessFile(spoolPath.toFile(), "rw");
        } catch (IOException | SecurityException e) {
            try { Files.deleteIfExists(spoolPath); } catch (IOException | SecurityException ignored) {}
            spoolPath = null;
            throw e;
        }
    }

    // Disk offsets are a circular FIFO. The file never grows beyond diskLimit,
    // even during prolonged movement; only unconsumed bytes occupy the ring.
    private void writeSpool(byte[] frame, long offset) throws IOException {
        int first = (int)Math.min(frame.length, diskLimit - offset);
        spool.seek(offset); spool.write(frame, 0, first);
        if (first < frame.length) {
            spool.seek(0); spool.write(frame, first, frame.length - first);
        }
    }

    private Frame take() throws IOException, InterruptedException {
        synchronized (lock) {
            while (!closed && waiting.isEmpty()) lock.wait();
            if (closed) return null;
            Frame f = waiting.removeFirst();
            if (f.data != null) memoryBytes -= f.size;
            else {
                f.data = new byte[f.size];
                int first = (int)Math.min(f.size, diskLimit - f.diskOffset);
                spool.seek(f.diskOffset); spool.readFully(f.data, 0, first);
                if (first < f.size) {
                    spool.seek(0); spool.readFully(f.data, first, f.size - first);
                }
                diskBytes -= f.size;
                if (diskBytes == 0) {
                    diskTail = 0;
                    // Release disk space at the end of a burst.
                    try { spool.setLength(0); } catch (IOException ignored) {}
                }
            }
            lock.notifyAll();
            return f;
        }
    }

    private void decodeLoop() {
        Inflater inflater = new Inflater();
        byte[] raw = new byte[0];
        try {
            while (!closed) {
                Frame f = take();
                if (f == null) return;
                byte[] bytes = f.data;
                Edit edit;
                if ((bytes[0] & 255) == Protocol.CHUNK) {
                    ByteBuffer b = ByteBuffer.wrap(bytes);
                    int cx = b.getInt(1), cz = b.getInt(5), rawLength = b.getInt(9);
                    if (raw.length < rawLength) raw = new byte[rawLength];
                    inflate(inflater, bytes, raw, rawLength);
                    long[] states;
                    try { states = ChunkCodec.decode(raw, rawLength); }
                    catch (IllegalArgumentException e) { throw new IOException("bad chunk states", e); }
                    Chunk prepared = new Chunk(cx, cz);
                    try { prepared.setAllStates(states); prepared.markFilled(); }
                    finally { ChunkCodec.releaseStates(states); }
                    edit = new Edit(prepared, null, f.received);
                } else {
                    edit = new Edit(null, (BlockUpdatePacket)Packets.decode(bytes), f.received);
                }
                while (!closed && !ready.offer(edit, 100, TimeUnit.MILLISECONDS)) { /* bounded prepared stage */ }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (!closed) failure.accept(new IOException("chunk decoder interrupted", e));
        } catch (IOException | RuntimeException e) {
            if (!closed) failure.accept(e instanceof IOException ? (IOException)e : new IOException("chunk decoder failed", e));
        } catch (OutOfMemoryError e) {
            // Fail the connection explicitly rather than let the socket reader
            // hang forever waiting for a dead decoder.
            if (!closed) failure.accept(new IOException("insufficient memory preparing streamed chunks", e));
        } finally {
            inflater.end();
            close();
            ready.clear();
        }
    }

    private static void inflate(Inflater inf, byte[] frame, byte[] raw, int length) throws IOException {
        inf.reset();
        inf.setInput(frame, HEADER, frame.length - HEADER);
        int offset = 0;
        try {
            while (offset < length) {
                int n = inf.inflate(raw, offset, length - offset);
                if (n == 0) break;
                offset += n;
            }
            // A valid deflate stream may finish consuming its checksum only
            // after filling the requested output length.
            if (offset == length && !inf.finished()) {
                byte[] extra = new byte[1];
                if (inf.inflate(extra) != 0) throw new IOException("chunk exceeds declared raw size");
            }
            if (offset != length || !inf.finished() || inf.getRemaining() != 0)
                throw new IOException("invalid chunk inflate: " + offset + "/" + length);
        } catch (DataFormatException e) { throw new IOException("bad chunk compression", e); }
    }

    int drain(Sink sink, int max, long budgetNanos) {
        long end = System.nanoTime() + budgetNanos;
        int applied = 0;
        while (!closed && applied < max) {
            Edit e = ready.poll();
            if (e == null) break;
            e.apply(sink);
            lastAppliedAgeNanos = System.nanoTime() - e.received;
            applied++;
            if (System.nanoTime() >= end) break;
        }
        return applied;
    }

    String stats() {
        synchronized (lock) {
            return String.format("chunk queue: %d wire / %d prepared, %.1f MiB RAM / %.1f MiB spool, wait %d (%d ms), apply %.0f ms",
                    waiting.size(), ready.size(), memoryBytes/(double)MIB, diskBytes/(double)MIB,
                    backpressureCount, backpressureNanos/1_000_000L, lastAppliedAgeNanos/1_000_000.0);
        }
    }

    @Override public void close() {
        synchronized (lock) {
            if (closed) return;
            closed = true;
            waiting.clear(); ready.clear();
            memoryBytes = diskBytes = 0;
            if (spool != null) {
                try { spool.close(); } catch (IOException ignored) {}
                spool = null;
            }
            if (spoolPath != null) {
                try { Files.deleteIfExists(spoolPath); }
                catch (IOException | SecurityException e) {
                    // Best effort fallback if antivirus/OS temporarily holds the file.
                    try { spoolPath.toFile().deleteOnExit(); } catch (SecurityException ignored) {}
                }
                spoolPath = null;
            }
            lock.notifyAll();
        }
        decoder.interrupt();
    }
}
