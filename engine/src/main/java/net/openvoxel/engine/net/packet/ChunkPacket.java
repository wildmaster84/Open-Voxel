package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

/** S to C: one compressed chunk column. */
public final class ChunkPacket extends Packet {

    public int chunkX, chunkZ;
    public int rawLength;
    public byte[] compressed = new byte[0];

    @Override public int id() { return Protocol.CHUNK; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.i32(chunkX).i32(chunkZ)
         .u32(rawLength).u32(compressed.length)
         .bytes(compressed);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        chunkX = r.i32();
        chunkZ = r.i32();
        rawLength = (int) r.u32();
        int compLen = (int) r.u32();
        compressed = new byte[compLen];
        r.bytes(compressed);
    }
}
