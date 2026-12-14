package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

/** S to C: disconnect reason. Also sent pre-login in place of HELLO_ACK. */
public final class KickPacket extends Packet {

    public String reason = "";

    @Override public int id() { return Protocol.KICK; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException { w.utf(reason); }
    @Override public void read(Protocol.PayloadReader r) throws IOException { reason = r.utf(); }
}
