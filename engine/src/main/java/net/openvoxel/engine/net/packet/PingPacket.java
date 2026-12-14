package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

/**
 * C to S: RTT probe. The server echoes the timestamp back as PONG.
 *
 * <p>Two forms share the id. The server-list probe (ServerPinger) sends a
 * payload-less PING and gets online/max back; the in-game probe carries a
 * nanosecond timestamp. A timestamp of 0 is not a real probe value, so the
 * empty form is written whenever it is unset and detected by "no bytes left".
 */
public final class PingPacket extends Packet {

    /** 0 = the server-list probe form (no payload). */
    public long timestamp;

    @Override public int id() { return Protocol.PING; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        if (timestamp != 0) w.i64(timestamp);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        timestamp = r.hasMore() ? r.i64() : 0;
    }
}
