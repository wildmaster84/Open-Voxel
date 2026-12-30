package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.world.block.Block;

// C to S: creative palette pick. Nothing is granted locally - the server
// puts the block in the main hand and the resulting sync applies it.
public final class CreativeSetHeldPacket extends Packet {

    public int blockTypeId;

    @Override public int id() { return Protocol.CREATIVE_SET_HELD; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException { w.i32(blockTypeId); }
    @Override public void read(Protocol.PayloadReader r) throws IOException { blockTypeId = r.i32(); }
}
