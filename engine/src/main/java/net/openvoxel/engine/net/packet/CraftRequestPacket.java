package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

public final class CraftRequestPacket extends Packet {

    public String recipeId = "";

    @Override public int id() { return Protocol.CRAFT_REQUEST; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.utf(recipeId);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        recipeId = r.utf();
    }
}
