package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: a bounded PNG for a server UI element. Sent before UI_OPEN and
// cached for the connection's lifetime. Over-cap payloads are dropped.
public final class UiAssetPacket extends Packet {

    public String assetId = "";
    public byte[] png = new byte[0];

    @Override public int id() { return Protocol.UI_ASSET; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.utf(assetId).u32(png.length).bytes(png);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        assetId = r.utf();
        long len = r.u32();
        if (len > 0 && len <= Protocol.UI_MAX_ASSET_BYTES) {
            png = new byte[(int) len];
            r.bytes(png);
        } else {
            png = new byte[0];
        }
    }
}
