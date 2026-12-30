package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.world.block.Block;

// C to S: middle-click pick block. The client only names the block type; the
// server decides what that means for the player's hand (creative grant, or
// survival hotbar select / swap / drop).
public final class PickBlockPacket extends Packet {

    public int blockTypeId;

    @Override public int id() { return Protocol.PICK_BLOCK; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException { w.i32(blockTypeId); }
    @Override public void read(Protocol.PayloadReader r) throws IOException { blockTypeId = r.i32(); }
}
