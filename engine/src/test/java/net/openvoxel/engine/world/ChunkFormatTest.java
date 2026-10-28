package net.openvoxel.engine.world;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;

import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

/**
 * Chunk/section format versioning: stamped blobs must round-trip, legacy
 * (pre-stamp) blobs must load AND mark the chunk dirty for self-upgrade,
 * and unknown versions must fail as clean exceptions (never misparse).
 */
public class ChunkFormatTest {

    static int failures = 0;

    static void check(String name, boolean ok) {
        System.out.println((ok ? "  PASS " : "  FAIL ") + name);
        if (!ok) failures++;
    }

    public static void main(String[] args) throws Exception {
        long stone = BlockType.STONE.getId();

        // --- 1. current-format round trip: content survives, NOT dirty ---
        Chunk c = new Chunk(4, -7);
        c.setState(3, 20, 5, stone);
        c.markClean();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        c.write(new DataOutputStream(bo));
        byte[] stamped = bo.toByteArray();

        Chunk r = new Chunk(4, -7);
        r.read(new DataInputStream(new ByteArrayInputStream(stamped)));
        check("stamped round trip keeps block", r.getState(3, 20, 5) == stone);
        check("stamped round trip keeps air", r.getState(0, 0, 0) == 0L);
        check("current-format load is not dirty", !r.isDirty());

        // --- 2. legacy blob (stamp zeroed): loads AND marks dirty ---
        byte[] legacy = stamped.clone();
        legacy[0] = 0; legacy[1] = 0; // high u16 of the head i32 -> version 0
        Chunk l = new Chunk(4, -7);
        l.read(new DataInputStream(new ByteArrayInputStream(legacy)));
        check("legacy chunk loads content", l.getState(3, 20, 5) == stone);
        check("legacy chunk marked dirty for self-upgrade", l.isDirty());

        // --- 3. future chunk format fails cleanly, not as a misparse ---
        byte[] future = stamped.clone();
        future[1] = 2; // version 2 in the high u16
        Chunk f = new Chunk(4, -7);
        try {
            f.read(new DataInputStream(new ByteArrayInputStream(future)));
            check("future chunk format rejected", false);
        } catch (java.io.IOException e) {
            check("future chunk format rejected cleanly", e.getMessage().contains("newer"));
        }

        // --- 4. section registry: hand-built v2 blob decodes + migrates ---
        int v2Water = (int) BlockState.asWater(BlockType.WATER.getId(), 5, true);
        byte[] sec = new byte[1 + 1 + 1 + 2 + 2 * 4 + 4 + 256 * 8];
        int p = 0;
        sec[p++] = 2;                    // version: v2 (32-bit states)
        sec[p++] = 0;                    // direct: false
        sec[p++] = 4;                    // bitsPerBlock
        sec[p] = 2; sec[p + 1] = 0; p += 2; // palSize = 2, little-endian
        // palette entry 0 = air
        sec[p++] = 0; sec[p++] = 0; sec[p++] = 0; sec[p++] = 0;
        // palette entry 1 = v2Water, int LE
        sec[p++] = (byte) v2Water;
        sec[p++] = (byte) (v2Water >>> 8);
        sec[p++] = (byte) (v2Water >>> 16);
        sec[p++] = (byte) (v2Water >>> 24);
        // dataLen = 256, int LE
        sec[p++] = 0; sec[p++] = 1; sec[p++] = 0; sec[p++] = 0;
        // data[0] low nibble = palette index 1 -> water at (0,0,0)
        sec[p] = 1;

        check("peekVersion reads v2 stamp", BlockSectionStorage.peekVersion(sec) == 2);
        BlockSectionStorage s = BlockSectionStorage.deserialize(sec);
        check("v2 section migrates water state",
                s.getId(0, 0, 0) == BlockState.fromV2(v2Water));
        check("v2 section air stays air", s.getId(1, 0, 0) == 0L);

        // --- 5. unknown section version fails cleanly ---
        byte[] bad = sec.clone();
        bad[0] = 99;
        try {
            BlockSectionStorage.deserialize(bad);
            check("unknown section version rejected", false);
        } catch (IllegalArgumentException e) {
            check("unknown section version rejected cleanly", true);
        }

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURES");
        if (failures > 0) System.exit(1);
    }
}
