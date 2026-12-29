package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

public final class CraftResultPacket extends Packet {

    public String recipeId = "";
    public boolean ok;
    public String message = "";

    @Override public int id() { return Protocol.CRAFT_RESULT; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.utf(recipeId).u8(ok ? 1 : 0).utf(message);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        recipeId = r.utf();
        ok = r.u8() != 0;
        message = r.utf();
    }
}
