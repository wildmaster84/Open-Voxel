package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// C to S: empty. Death-screen respawn request; answered with SPAWN + HEALTH.
public final class RespawnPacket extends Packet {

    @Override public int id() { return Protocol.RESPAWN; }
    @Override public void write(Protocol.PayloadWriter w) throws IOException { }
    @Override public void read(Protocol.PayloadReader r) throws IOException { }
}
