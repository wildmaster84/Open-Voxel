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

    private final Object ioLock = new Object();

    private final Map<Long, ChunkIndexEntry> index = new HashMap<>();
    private boolean indexLoaded = false;

    /** File length as of the last index build or our own append. If a load
     *  observes a different length, another writer (or a stale in-memory
     *  view) touched the file and the index is rebuilt before trusting it. */
    private long indexFileLength = -1;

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

    private void buildIndexIfNeeded(RandomAccessFile raf) throws IOException {
        if (indexLoaded) return;

        index.clear();
        verifyHeader(raf);

        final long fileLen = raf.length();
        // Guard the (int) narrowing below: past 2GB it wraps negative and the
        // allocation dies with an opaque NegativeArraySizeException (and any
        // oversize value would be read into a wrongly-sized buffer). Refuse
        // clearly instead - see the cap's doc.
        if (fileLen > MAX_WORLD_FILE_BYTES) {
            throw new IOException("world.dat is " + fileLen + " bytes (limit "
                    + MAX_WORLD_FILE_BYTES + ") - corrupt or not a world file");
        }
        // Read the whole file once: the resync scan below needs random access
        // to bytes past a torn record anyway, and one bulk read beats a seek
        // per record on every load.
        byte[] file = new byte[(int) fileLen];
        raf.seek(0);
        raf.readFully(file);

        long pos = HEADER_SIZE;
        while (pos + 12 <= fileLen) {
            int cx = readInt(file, pos);
            int cz = readInt(file, pos + 4);
            int len = readInt(file, pos + 8);
            if (isPlausibleRecord(file, fileLen, pos, cx, cz, len)) {
                index.put(net.openvoxel.engine.world.ChunkKey.key(cx, cz),
                        new ChunkIndexEntry(cx, cz, pos + 12, len));
                pos += 12 + len;
            } else {
                // Torn interleaved write (two processes appending at once) or
                // a partial record from a killed save: the framing is broken
                // HERE, but records further on are usually intact. Scan forward
                // for the next plausible record and keep going — without this,
                // everything after the tear is stranded and the world reopens
                // as fresh terrain (the reported "world regenerated" bug).
                long next = findNextPlausibleRecord(file, fileLen, pos + 1);
                if (next < 0) break;
                pos = next;
            }
        }

        indexLoaded = true;
        indexFileLength = fileLen;
    }

    /** Framing sanity: positive length that fits in the file, and a gzip
     *  magic where the blob should be. Not cryptographic — just enough to
     *  distinguish a real record from interleaved/zeroed garbage. */
    private static boolean isPlausibleRecord(byte[] file, long fileLen,
                                             long pos, int cx, int cz, int len) {
        if (len <= 0 || len > fileLen) return false;
        if (pos + 12 + len > fileLen) return false;
        int o = (int) (pos + 12);
        return (file[o] & 0xff) == 0x1f && (file[o + 1] & 0xff) == 0x8b;
    }

    private static long findNextPlausibleRecord(byte[] file, long fileLen, long from) {
        for (long p = from; p + 12 <= fileLen; p++) {
            int len = readInt(file, p + 8);
            if (len <= 0 || len > fileLen) continue;
            if (p + 12 + len > fileLen) continue;
            int o = (int) (p + 12);
            if ((file[o] & 0xff) == 0x1f && (file[o + 1] & 0xff) == 0x8b) return p;
        }
        return -1;
    }

    private static int readInt(byte[] b, long off) {
        int o = (int) off;
        return ((b[o] & 0xff) << 24) | ((b[o + 1] & 0xff) << 16)
                | ((b[o + 2] & 0xff) << 8) | (b[o + 3] & 0xff);
    }

    private static long chunkKey(int cx, int cz) {
        return net.openvoxel.engine.world.ChunkKey.key(cx, cz);
    }

    public void saveChunk(Chunk chunk) throws IOException {
        synchronized (ioLock) {
            ensureWorldFile();

            try (RandomAccessFile raf = new RandomAccessFile(worldFile, "rw");
                 java.nio.channels.FileLock lock = raf.getChannel().tryLock()) {
                // Cross-process guard: two JVMs over one world.dat (old game
                // still saving while a new one opens, or integrated + dedicated
                // server on one dir) computed append offsets independently and
                // interleaved their writes — that torn framing is exactly the
                // corruption the resync scan in buildIndexIfNeeded recovers.
                if (lock == null) {
                    throw new IOException("world.dat is locked by another process");
                }
                buildIndexIfNeeded(raf);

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
            }
        }
    }

    /** Returns null ONLY when the chunk was never saved. A real I/O or
     *  format error throws — callers must not mistake a broken disk for
     *  "generate fresh terrain" (that would overwrite the player's build). */
    public Chunk loadChunk(int cx, int cz) {
        synchronized (ioLock) {
            try {
                ensureWorldFile();
                try (RandomAccessFile raf = new RandomAccessFile(worldFile, "r")) {
                    buildIndexIfNeeded(raf);

                    // Another writer (integrated + dedicated server on one dir,
                    // or a crashed save) can change the file out from under a
                    // once-built index. Rebuild if the length moved.
                    if (raf.length() != indexFileLength) {
                        indexLoaded = false;
                        buildIndexIfNeeded(raf);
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
                            // retry the lookup once before giving up.
                            indexLoaded = false;
                            buildIndexIfNeeded(raf);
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
                }
            } catch (IOException e) {
                throw new java.io.UncheckedIOException("world save read failed for chunk "
                        + cx + "," + cz, e);
            }
        }
    }
}
