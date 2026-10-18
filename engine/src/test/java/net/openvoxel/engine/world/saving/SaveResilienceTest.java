package net.openvoxel.engine.world.saving;

import net.openvoxel.engine.world.AbstractBlock;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

import java.io.File;
import java.io.RandomAccessFile;

/**
 * Save format resilience: the append-only record framing must survive a torn
 * interleaved write (two processes appending at overlapping offsets) without
 * stranding every record after the tear — the "world reopens as fresh" bug.
 */
public class SaveResilienceTest {

    public static void main(String[] args) throws Exception {
        File dir = new File("target/save-resilience");
        del(dir);

        // 1. Build a world with edits in many chunks, save.
        World w = new World(42L, dir);
        for (int cx = 0; cx < 6; cx++) {
            for (int cz = 0; cz < 6; cz++) {
                w.setBlock(cx * 16 + 3, 80, cz * 16 + 3,
                        new AbstractBlock(BlockState.make(BlockType.STONE.getId())));
            }
        }
        w.save();
        File dat = new File(dir, "world.dat");

        // 2. Simulate the corruption seen in the wild: a torn record (header
        // claims a blob that never fully lands) followed by a valid record for
        // a chunk the original writer never saved — as a second writer would
        // produce. The tear must not strand the later record.
        try (RandomAccessFile raf = new RandomAccessFile(dat, "rw")) {
            long end = raf.length();
            raf.seek(end);
            raf.writeInt(99); raf.writeInt(99); raf.writeInt(6);
            raf.write(new byte[]{0x1f, (byte)0x8b, 0x08, 0, 0, 0});
            byte[] blob = gzipRecord(7, 7);
            raf.writeInt(7); raf.writeInt(7); raf.writeInt(blob.length);
            raf.write(blob);
        }

        // 3. Reload: the torn record must not strand chunk 7,7 behind it.
        World w2 = new World(42L, dir);
        long st = w2.getBlock(3, 80, 3).getState();
        check("pre-tear chunk edit survives",
                BlockState.typeId(st) == BlockType.STONE.getId());
        Chunk c77 = w2.getChunk(7, 7);
        check("post-tear chunk 7,7 recovered (not stranded)",
                c77 != null && c77.getBlock(0, 0, 0).getType() != BlockType.AIR);

        // 4. Re-save on the recovered index must not corrupt further.
        w2.setBlock(3, 90, 3, new AbstractBlock(BlockState.make(BlockType.STONE.getId())));
        w2.save();
        World w3 = new World(42L, dir);
        check("save-after-recovery round-trips",
                BlockState.typeId(w3.getBlock(3, 90, 3).getState()) == BlockType.STONE.getId()
                && w3.getChunk(7, 7).getBlock(0, 0, 0).getType() != BlockType.AIR);

        del(dir);
        System.out.println("SaveResilienceTest: all checks passed");
    }

    static byte[] gzipRecord(int cx, int cz) throws Exception {
        // A REAL chunk record: Chunk.read must be able to consume it.
        Chunk c = new Chunk(cx, cz);
        c.setBlock(0, 0, 0, new AbstractBlock(BlockState.make(BlockType.STONE.getId())));
        c.markFilled();
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream dos = new java.io.DataOutputStream(
                new java.util.zip.GZIPOutputStream(baos));
        dos.writeInt(cx); dos.writeInt(cz);
        c.write(dos);
        dos.close();
        return baos.toByteArray();
    }

    static void check(String name, boolean ok) {
        if (!ok) { System.out.println("FAIL: " + name); System.exit(1); }
    }

    static void del(File f) {
        if (!f.exists()) return;
        if (f.isDirectory()) { File[] k = f.listFiles(); if (k != null) for (File c : k) del(c); }
        f.delete();
    }
}
