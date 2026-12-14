package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

/**
 * S to C: login accepted. Seed, health and the view-distance cap were all
 * appended over time, so each is EOF-tolerant - an older server simply
 * omits the tail and the field keeps its default.
 */
public final class HelloAckPacket extends Packet {

    public boolean accepted;
    public String message = "";
    public double spawnX, spawnY, spawnZ;
    public long seed;
    public float health = 20f;
    /** 0 = server sent no cap (client keeps its own setting). */
    public int viewDistanceCap;

    @Override public int id() { return Protocol.HELLO_ACK; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.u8(accepted ? 1 : 0).utf(message)
         .f64(spawnX).f64(spawnY).f64(spawnZ)
         .i64(seed).f32(health).u8(viewDistanceCap);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        accepted = r.u8() == 1;
        message = r.utf();
        spawnX = r.f64(); spawnY = r.f64(); spawnZ = r.f64();
        if (r.hasMore()) seed = r.i64();
        if (r.hasMore()) health = r.f32();
        if (r.hasMore()) viewDistanceCap = r.u8();
    }
}
