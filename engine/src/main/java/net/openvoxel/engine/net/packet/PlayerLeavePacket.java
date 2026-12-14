package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: another player left.
public final class PlayerLeavePacket extends Packet {

    public String uuid = "";

    @Override public int id() { return Protocol.PLAYER_LEAVE; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException { w.utf(uuid); }
    @Override public void read(Protocol.PayloadReader r) throws IOException { uuid = r.utf(); }
}
