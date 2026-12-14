package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

/**
 * S to C: echoed PING timestamp.
 *
 * <p>Two forms share the id, and both are exactly 8 bytes, so the form
 * cannot be told from the payload: the server-list probe reply (online/max)
 * is only ever read by {@code ServerPinger}, which calls {@link #readProbe}.
 * Everything else is the in-game echo of the client's timestamp.
 */
public final class PongPacket extends Packet {

    public long timestamp;

    /** True on the server-list probe form (online/max instead of a timestamp). */
    public boolean probe;
    public int online;
    public int max;

    /** The reply to a payload-less PING: player count for the server list. */
    public static PongPacket probe(int online, int max) {
        PongPacket p = new PongPacket();
        p.probe = true;
        p.online = online;
        p.max = max;
        return p;
    }

    @Override public int id() { return Protocol.PONG; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        if (probe) w.u32(online).u32(max);
        else w.i64(timestamp);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        timestamp = r.i64();
    }

    /** Reads the probe form. Only ServerPinger calls this. */
    public void readProbe(Protocol.PayloadReader r) throws IOException {
        probe = true;
        online = (int) r.u32();
        max = (int) r.u32();
    }
}
