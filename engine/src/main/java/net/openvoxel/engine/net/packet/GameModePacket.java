package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: authoritative game mode (MODE_SURVIVAL / MODE_CREATIVE).
public final class GameModePacket extends Packet {

    public int mode;

    @Override public int id() { return Protocol.GAME_MODE; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException { w.u8(mode); }
    @Override public void read(Protocol.PayloadReader r) throws IOException { mode = r.u8(); }
}
