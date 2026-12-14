package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: a plugin asset (v14). Written into the client's asset cache;
// the path is validated by the handler before it touches disk.
public final class AssetPacket extends Packet {

    public String path = "";
    public byte[] bytes = new byte[0];

    @Override public int id() { return Protocol.ASSET; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.utf(path).i32(bytes.length).bytes(bytes);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        path = r.utf();
        int len = r.i32();
        bytes = new byte[len];
        r.bytes(bytes);
    }
}
