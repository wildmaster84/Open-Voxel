package net.openvoxel.engine.world.saving;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.HashMap;
import java.util.Map;

import net.openvoxel.engine.world.Chunk;

public class SaveManager {
    private final File worldDir;
    private final File worldFile;

    private static final String WORLD_MAGIC = "WVLD";
    private static final int    WORLD_VER   = 1;

    private static final int HEADER_SIZE = 4 + 4 + 8;

    /** Hard cap for the whole-file index slurp: 512MB is orders of
     *  magnitude past any real per-world data file, and the (int) length
     *  cast below breaks down at 2GB regardless. */
    private static final long MAX_WORLD_FILE_BYTES = 512L * 1024 * 1024;

    /** Sidecar index file (next to world.dat): magic, version, the
     *  world.dat length it describes, then (cx, cz, offset, length)
     *  entries. Written atomically; trusted ONLY when the stored length
     *  matches the current world.dat — any writer that appends also
     *  rewrites the sidecar, so a stale sidecar is detected, never
     *  followed. Pure optimization: unreadable/absent/mismatched means
     *  fall back to the scan, and world.dat stays the source of truth
     *  (the old game reads it fine; this is additive). */
    private static final String SIDECAR_MAGIC = "WVID";
    private static final int    SIDECAR_VER   = 1;

    private final Object ioLock = new Object();

    private final Map<Long, ChunkIndexEntry> index = new HashMap<>();
    private boolean indexLoaded = false;

    /** File length as of the last index build or our own append. If a load
     *  observes a different length, another writer (or a stale in-memory
     *  view) touched the file and the index is rebuilt before trusting it. */
    private long indexFileLength = -1;
	/** Set when the in-memory index changed but the sidecar was not rewritten.
	 *  Staleness is safe: open() rescans when world.dat length != indexFileLength. */
	private boolean indexDirty = false;
	private long lastSidecarWrite = 0;

    /** Persistent handles, one per mode, opened lazily and kept for this
     *  SaveManager's lifetime ({@link #close()} releases them). loadChunk
     *  and saveChunk used to open + close a RandomAccessFile per call —
     *  two syscalls and fd churn for every chunk. "r" stays separate from
     *  "rw" so a read-only world.dat keeps loading (saves fail with an
     *  IOException, exactly as before). */
    private RandomAccessFile readHandle;
    private RandomAccessFile writeHandle;

    /** Default save location (dedicated server): ./world relative to CWD. */
    public SaveManager() {
        this(new File("./world"));
    }

    /** Explicit save directory (singleplayer per-world saves). */
    public SaveManager(File dir) {
        this.worldDir  = dir;
        this.worldFile = new File(dir, "world.dat");
    }

    /** Entity store (players, mobs, items) — lives beside world.dat. */
    public File entitiesFile() { return new File(worldDir, "entities.dat"); }

    private void ensureWorldFile() throws IOException {
        if (!worldDir.exists()) worldDir.mkdirs();
        if (!worldFile.exists()) {
            try (RandomAccessFile raf = new RandomAccessFile(worldFile, "rw")) {
                raf.seek(0);
                raf.writeBytes(WORLD_MAGIC);
                raf.writeInt(WORLD_VER);
                raf.writeLong(0L);
            }
        }
    }

    private void verifyHeader(RandomAccessFile raf) throws IOException {
        raf.seek(0);
        byte[] magic = new byte[4];
        raf.readFully(magic);
        String m = new String(magic, java.nio.charset.StandardCharsets.US_ASCII);
        if (!WORLD_MAGIC.equals(m)) {
            throw new IOException("Bad world magic: " + m);
        }
        int ver = raf.readInt();
        if (ver != WORLD_VER) {
            throw new IOException("Unsupported world version: " + ver);
        }
        raf.readLong();
    }

    /** Lazily-opened persistent read handle. */
    private RandomAccessFile readHandle() throws IOException {
        ensureWorldFile();
        if (readHandle == null) readHandle = new RandomAccessFile(worldFile, "r");
        return readHandle;
    }

    /** Lazily-opened persistent write handle. */
    private RandomAccessFile writeHandle() throws IOException {
        ensureWorldFile();
        if (writeHandle == null) writeHandle = new RandomAccessFile(worldFile, "rw");
        return writeHandle;
    }

    /** Releases the persistent handles (the SaveManager is single-use
     *  afterwards — World re-creates it per session). Idempotent and
     *  lock-safe: called from World.close(). */
    public void close() {
        synchronized (ioLock) {
            try { if (readHandle != null) readHandle.close(); } catch (IOException ignored) {}
            readHandle = null;
            try { if (writeHandle != null) writeHandle.close(); } catch (IOException ignored) {}
            writeHandle = null;
        }
    }

    /** @param allowSidecar false forces a file scan (used by the
     *  coords-mismatch resync: the sidecar legitimately describes this
     *  same file length, so trusting it would reproduce the very stale
     *  entries we are recovering from). */
    private void buildIndexIfNeeded(RandomAccessFile raf, boolean allowSidecar) throws IOException {
        if (indexLoaded) return;

        index.clear();
        verifyHeader(raf);

        final long fileLen = raf.length();
        // Refuse oversize files clearly instead of trusting a wrongly-sized
        // buffer — see the cap's doc.
        if (fileLen > MAX_WORLD_FILE_BYTES) {
            throw new IOException("world.dat is " + fileLen + " bytes (limit "
                    + MAX_WORLD_FILE_BYTES + ") - corrupt or not a world file");
        }

        // Sidecar fast path: a previously persisted index that describes
        // this exact file length is trusted without re-scanning.
        if (allowSidecar && loadSidecarIndex(fileLen)) return;

        scanIndex(raf, fileLen);

        indexLoaded = true;
        indexFileLength = fileLen;
        // Persist the scan so the next open (this or another process) can
        // skip it. Best-effort: the sidecar is an optimization.
        writeSidecarIndex();
    }

    /** Seek-based record walk: 12-byte header + 2-byte gzip magic read per
     *  record, then a straight seek past the blob. O(records) small reads,
     *  O(1) memory — the old scan slurped the whole file (up to the 512MB
     *  cap) on every first load. */
    private void scanIndex(RandomAccessFile raf, long fileLen) throws IOException {
        final byte[] header = new byte[12];
        final byte[] magic = new byte[2];
        long pos = HEADER_SIZE;
        while (pos + 12 <= fileLen) {
            raf.seek(pos);
            raf.readFully(header);
            int cx = readIntBE(header, 0);
            int cz = readIntBE(header, 4);
            int len = readIntBE(header, 8);
            if (len > 0 && len <= fileLen && pos + 12L + len <= fileLen
                    && hasGzipMagic(raf, pos + 12, magic)) {
                index.put(chunkKey(cx, cz), new ChunkIndexEntry(cx, cz, pos + 12, len));
                pos += 12L + len;
            } else {
                // Torn interleaved write (two processes appending at once) or
                // a partial record from a killed save: the framing is broken
                // HERE, but records further on are usually intact. Scan forward
                // for the next plausible record and keep going — without this,
                // everything after the tear is stranded and the world reopens
                // as fresh terrain (the reported "world regenerated" bug).
                long next = findNextPlausibleRecord(raf, fileLen, pos + 1);
                if (next < 0) break;
                pos = next;
            }
        }
    }

    /** Reads the 2-byte gzip magic at {@code at}. Safe to call only when
     *  at + 2 <= fileLen (callers guarantee it via the length checks). */
    private static boolean hasGzipMagic(RandomAccessFile raf, long at, byte[] magic)
            throws IOException {
        raf.seek(at);
        raf.readFully(magic);
        return (magic[0] & 0xff) == 0x1f && (magic[1] & 0xff) == 0x8b;
    }

    /** Windowed resync scan: reads 64KB windows (50% overlap so records
     *  straddling a seam are still found) instead of holding the whole
     *  file in memory. Only offsets whose header AND gzip magic fall
     *  inside the window are tested here; the overlap guarantees the
     *  rest are tested by the next window. */
    private static long findNextPlausibleRecord(RandomAccessFile raf, long fileLen, long from)
            throws IOException {
        final int W = 1 << 16;
        byte[] win = new byte[W];
        long base = from;
        while (base + 12 <= fileLen) {
            int want = (int) Math.min(W, fileLen - base);
            raf.seek(base);
            raf.readFully(win, 0, want);
            // Last p whose header (12) + gzip magic (2) fit in this window.
            long limit = base + want - 14;
            for (long p = Math.max(base, from); p <= limit; p++) {
                int o = (int) (p - base);
                int len = ((win[o + 8] & 0xff) << 24) | ((win[o + 9] & 0xff) << 16)
                        | ((win[o + 10] & 0xff) << 8) | (win[o + 11] & 0xff);
                if (len <= 0 || len > fileLen) continue;
                if (p + 12L + len > fileLen) continue;
                int mo = o + 12;
                if ((win[mo] & 0xff) == 0x1f && (win[mo + 1] & 0xff) == 0x8b) return p;
            }
            base += W / 2;
        }
        return -1;
    }

    /** Loads world.idx into the in-memory index. Returns false (and leaves
     *  the index untouched) unless the sidecar is well-formed AND describes
     *  exactly this world.dat length. */
    private boolean loadSidecarIndex(long fileLen) {
        File sidecar = new File(worldDir, "world.idx");
        if (!sidecar.isFile()) return false;
        try (DataInputStream dis = new DataInputStream(
                new java.io.FileInputStream(sidecar))) {
            byte[] m = new byte[4];
            dis.readFully(m);
            if (!SIDECAR_MAGIC.equals(new String(m, java.nio.charset.StandardCharsets.US_ASCII)))
                return false;
            if (dis.readInt() != SIDECAR_VER) return false;
            if (dis.readLong() != fileLen) return false; // world.dat moved on: rescan
            int n = dis.readInt();
            // Sanity: every entry needs at least 14 bytes in world.dat
            // (12-byte header + 2-byte gzip magic), and this bound also
            // keeps a corrupt count from allocating a huge map.
            if (n < 0 || n > fileLen / 14) return false;
            Map<Long, ChunkIndexEntry> loaded = new HashMap<>(Math.max(16, n * 2));
            for (int i = 0; i < n; i++) {
                int cx = dis.readInt();
                int cz = dis.readInt();
                long off = dis.readLong();
                int length = dis.readInt();
                if (length <= 0 || off < HEADER_SIZE + 12L || off + length > fileLen)
                    return false;
                if (loaded.put(chunkKey(cx, cz), new ChunkIndexEntry(cx, cz, off, length)) != null)
                    return false; // duplicate key: corrupt sidecar
            }
            index.clear();
            index.putAll(loaded);
            indexLoaded = true;
            indexFileLength = fileLen;
            return true;
        } catch (IOException | RuntimeException e) {
            return false; // unreadable/corrupt sidecar: fall back to the scan
        }
    }

    /** Atomically rewrites world.idx from the in-memory index. Best-effort:
     *  never lets sidecar trouble fail a save or a load. */
    private void writeSidecarIndex() {
        File tmp = new File(worldDir, "world.idx.tmp");
        File dst = new File(worldDir, "world.idx");
        try {
            java.io.DataOutputStream dos = new java.io.DataOutputStream(
                    new java.io.BufferedOutputStream(new java.io.FileOutputStream(tmp), 1 << 16));
            try {
                dos.writeBytes(SIDECAR_MAGIC);
                dos.writeInt(SIDECAR_VER);
                dos.writeLong(indexFileLength);
                dos.writeInt(index.size());
                for (ChunkIndexEntry e : index.values()) {
                    dos.writeInt(e.cx);
                    dos.writeInt(e.cz);
                    dos.writeLong(e.offset);
                    dos.writeInt(e.length);
                }
            } finally {
                dos.close();
            }
            try {
                java.nio.file.Files.move(tmp.toPath(), dst.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                java.nio.file.Files.move(tmp.toPath(), dst.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            lastSidecarWrite = System.currentTimeMillis();
            indexDirty = false;
        } catch (IOException e) {
            tmp.delete(); // stale .tmp must not linger as junk
        }
    }

    /** Persists the sidecar index if entries changed since the last write.
     *  Bulk savers (world close) call this once instead of paying a full
     *  index rewrite per chunk. */
    public void flushSidecar() {
        synchronized (ioLock) {
            if (indexDirty) writeSidecarIndex();
        }
    }

    private static int readIntBE(byte[] b, int o) {
        return ((b[o] & 0xff) << 24) | ((b[o + 1] & 0xff) << 16)
                | ((b[o + 2] & 0xff) << 8) | (b[o + 3] & 0xff);
    }

    private static long chunkKey(int cx, int cz) {
        return net.openvoxel.engine.world.ChunkKey.key(cx, cz);
    }

    public void saveChunk(Chunk chunk) throws IOException {
        synchronized (ioLock) {
            RandomAccessFile raf = writeHandle();
            // Cross-process guard: two JVMs over one world.dat (old game
            // still saving while a new one opens, or integrated + dedicated
            // server on one dir) computed append offsets independently and
            // interleaved their writes — that torn framing is exactly the
            // corruption the resync scan in buildIndexIfNeeded recovers.
            // The lock is per-call on the persistent handle; the handle
            // itself stays open (see writeHandle()).
            java.nio.channels.FileLock lock = raf.getChannel().tryLock();
            try {
                if (lock == null) {
                    throw new IOException("world.dat is locked by another process");
                }
                buildIndexIfNeeded(raf, true);

                int cx = chunk.getChunkX();
                int cz = chunk.getChunkZ();
                long key = chunkKey(cx, cz);

                byte[] blob;
                {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    try (DataOutputStream dos = new DataOutputStream(
                             new java.util.zip.GZIPOutputStream(baos))) {

                        dos.writeInt(cx);
                        dos.writeInt(cz);
                        chunk.write(dos);
                    }
                    blob = baos.toByteArray();
                }
                int newLen = blob.length;

                ChunkIndexEntry entry = index.get(key);

                if (entry != null && newLen <= entry.length) {
                    // In-place shrink: the 12-byte record header still holds
                    // the OLD length — rewrite it, then zero the stale tail
                    // so the next index build never serves garbage bytes.
                    raf.seek(entry.offset - 12);
                    raf.writeInt(cx);
                    raf.writeInt(cz);
                    raf.writeInt(newLen);
                    raf.write(blob);
                    int stale = entry.length - newLen;
                    byte[] zeros = new byte[Math.min(stale, 8192)];
                    while (stale > 0) {
                        int n = Math.min(stale, zeros.length);
                        raf.write(zeros, 0, n);
                        stale -= n;
                    }
                    entry.length = newLen;
                } else {
                    long recordStart = raf.length();
                    raf.seek(recordStart);

                    raf.writeInt(cx);
                    raf.writeInt(cz);
                    raf.writeInt(newLen);

                    long blobOffset = raf.getFilePointer();
                    raf.write(blob);

                    ChunkIndexEntry newEntry = new ChunkIndexEntry(cx, cz, blobOffset, newLen);
                    index.put(key, newEntry);
                    indexFileLength = raf.getFilePointer();
                }
                // The index (and possibly the file length) changed: mark the
                // sidecar dirty. Rewriting it per chunk made bulk saves
                // O(chunks x index entries) — with ~24k entries that was
                // ~35M syscalls on world close. Flush lazily instead (see
                // flushSidecar); staleness is safe because open() rescans
                // when world.dat length != indexFileLength.
                indexDirty = true;
                long now = System.currentTimeMillis();
                if (now - lastSidecarWrite >= 5_000L) writeSidecarIndex();
            } finally {
                if (lock != null) lock.release();
            }
        }
    }

    /** Returns null ONLY when the chunk was never saved. A real I/O or
     *  format error throws — callers must not mistake a broken disk for
     *  "generate fresh terrain" (that would overwrite the player's build). */
    public Chunk loadChunk(int cx, int cz) {
        synchronized (ioLock) {
            try {
                RandomAccessFile raf = readHandle();
                buildIndexIfNeeded(raf, true);

                // Another writer (integrated + dedicated server on one dir,
                // or a crashed save) can change the file out from under a
                // once-built index. Rebuild if the length moved.
                if (raf.length() != indexFileLength) {
                    indexLoaded = false;
                    buildIndexIfNeeded(raf, true);
                }

                long key = chunkKey(cx, cz);
                ChunkIndexEntry entry = index.get(key);
                if (entry == null) {
                    return null;
                }

                raf.seek(entry.offset);

                byte[] blob = new byte[entry.length];
                raf.readFully(blob);

                java.io.InputStream base = new ByteArrayInputStream(blob);

                boolean isGzip = blob.length >= 2 &&
                                 (blob[0] & 0xFF) == 0x1f &&
                                 (blob[1] & 0xFF) == 0x8b;

                try (DataInputStream dis = new DataInputStream(
                         isGzip ? new java.util.zip.GZIPInputStream(base) : base)) {

                    int fileCx = dis.readInt();
                    int fileCz = dis.readInt();
                    if (fileCx != cx || fileCz != cz) {
                        // Stale/cross-process index: the file was rewritten
                        // after this index was built (or two JVMs shared it).
                        // Rebuild the index from the file as it is NOW and
                        // retry the lookup once before giving up. The sidecar
                        // is bypassed here: it legitimately describes this
                        // same file length, so trusting it would reproduce
                        // the very stale entries we are recovering from.
                        indexLoaded = false;
                        buildIndexIfNeeded(raf, false);
                        ChunkIndexEntry retry = index.get(key);
                        if (retry == null) return null; // truly never saved
                        if (retry.offset == entry.offset && retry.length == entry.length) {
                            throw new IOException("Chunk coords mismatch in blob: " +
                                                  fileCx + "," + fileCz +
                                                  " expected " + cx + "," + cz);
                        }
                        raf.seek(retry.offset);
                        byte[] blob2 = new byte[retry.length];
                        raf.readFully(blob2);
                        java.io.InputStream base2 = new ByteArrayInputStream(blob2);
                        boolean gz2 = blob2.length >= 2 &&
                                      (blob2[0] & 0xFF) == 0x1f && (blob2[1] & 0xFF) == 0x8b;
                        try (DataInputStream dis2 = new DataInputStream(
                                 gz2 ? new java.util.zip.GZIPInputStream(base2) : base2)) {
                            int cx2 = dis2.readInt();
                            int cz2 = dis2.readInt();
                            if (cx2 != cx || cz2 != cz) {
                                throw new IOException("Chunk coords mismatch in blob: " +
                                                      cx2 + "," + cz2 +
                                                      " expected " + cx + "," + cz);
                            }
                            Chunk chunk = new Chunk(cx, cz);
                            chunk.read(dis2);
                            chunk.markFilled();
                            return chunk;
                        }
                    }
                    Chunk chunk = new Chunk(cx, cz);
                    chunk.read(dis);
                    chunk.markFilled(); // disk content counts as loaded ground
                    return chunk;
                }
            } catch (IOException e) {
                throw new java.io.UncheckedIOException("world save read failed for chunk "
                        + cx + "," + cz, e);
            }
        }
    }
}
