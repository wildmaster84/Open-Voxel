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
    private static final long MAX_WORLD_FILE_BYTES = 512L * 1024 * 1024;

    private static final String SIDECAR_MAGIC = "WVID";
    private static final int    SIDECAR_VER   = 1;

    private final Object ioLock = new Object();

    private final Map<Long, ChunkIndexEntry> index = new HashMap<>();
    private boolean indexLoaded = false;
    private long indexFileLength = -1;
	private boolean indexDirty = false;
	private long lastSidecarWrite = 0;

    private RandomAccessFile readHandle;
    private RandomAccessFile writeHandle;

    public SaveManager() {
        this(new File("./world"));
    }

    public SaveManager(File dir) {
        this.worldDir  = dir;
        this.worldFile = new File(dir, "world.dat");
    }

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

    private RandomAccessFile readHandle() throws IOException {
        ensureWorldFile();
        if (readHandle == null) readHandle = new RandomAccessFile(worldFile, "r");
        return readHandle;
    }

    private RandomAccessFile writeHandle() throws IOException {
        ensureWorldFile();
        if (writeHandle == null) writeHandle = new RandomAccessFile(worldFile, "rw");
        return writeHandle;
    }

    public void close() {
        synchronized (ioLock) {
            try { if (readHandle != null) readHandle.close(); } catch (IOException ignored) {}
            readHandle = null;
            try { if (writeHandle != null) writeHandle.close(); } catch (IOException ignored) {}
            writeHandle = null;
        }
    }

    private void buildIndexIfNeeded(RandomAccessFile raf, boolean allowSidecar) throws IOException {
        if (indexLoaded) return;

        index.clear();
        verifyHeader(raf);

        final long fileLen = raf.length();

        if (fileLen > MAX_WORLD_FILE_BYTES) {
            throw new IOException("world.dat is " + fileLen + " bytes (limit "
                    + MAX_WORLD_FILE_BYTES + ") - corrupt or not a world file");
        }

        if (allowSidecar && loadSidecarIndex(fileLen)) return;

        scanIndex(raf, fileLen);

        indexLoaded = true;
        indexFileLength = fileLen;
        writeSidecarIndex();
    }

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
                long next = findNextPlausibleRecord(raf, fileLen, pos + 1);
                if (next < 0) break;
                pos = next;
            }
        }
    }

    private static boolean hasGzipMagic(RandomAccessFile raf, long at, byte[] magic)
            throws IOException {
        raf.seek(at);
        raf.readFully(magic);
        return (magic[0] & 0xff) == 0x1f && (magic[1] & 0xff) == 0x8b;
    }

    private static long findNextPlausibleRecord(RandomAccessFile raf, long fileLen, long from)
            throws IOException {
        final int W = 1 << 16;
        byte[] win = new byte[W];
        long base = from;
        while (base + 12 <= fileLen) {
            int want = (int) Math.min(W, fileLen - base);
            raf.seek(base);
            raf.readFully(win, 0, want);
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
            if (dis.readLong() != fileLen) return false;
            int n = dis.readInt();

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
                    return false;
            }
            index.clear();
            index.putAll(loaded);
            indexLoaded = true;
            indexFileLength = fileLen;
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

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
            tmp.delete();
        }
    }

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
                indexDirty = true;
                long now = System.currentTimeMillis();
                if (now - lastSidecarWrite >= 5_000L) writeSidecarIndex();
            } finally {
                if (lock != null) lock.release();
            }
        }
    }

    public Chunk loadChunk(int cx, int cz) {
        synchronized (ioLock) {
            try {
                RandomAccessFile raf = readHandle();
                buildIndexIfNeeded(raf, true);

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
                        indexLoaded = false;
                        buildIndexIfNeeded(raf, false);
                        ChunkIndexEntry retry = index.get(key);
                        if (retry == null) return null;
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
                    chunk.markFilled();
                    return chunk;
                }
            } catch (IOException e) {
                throw new java.io.UncheckedIOException("world save read failed for chunk "
                        + cx + "," + cz, e);
            }
        }
    }
}
