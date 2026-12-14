package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: another player joined. The entity id was appended later and is
// EOF-tolerant - older servers omit it and hands simply never resolve.
public final class PlayerJoinPacket extends Packet {

    public String uuid = "";
    public String username = "";
    // 0 = server did not send one.
    public int entityId;

    @Override public int id() { return Protocol.PLAYER_JOIN; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.utf(uuid).utf(username).i32(entityId);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        uuid = r.utf();
        username = r.utf();
        if (r.hasMore()) entityId = r.i32();
    }
}
