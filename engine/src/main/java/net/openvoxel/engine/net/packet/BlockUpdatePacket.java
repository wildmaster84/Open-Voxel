package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.world.block.Block;

/** S to C: authoritative block state at a world position. */
public final class BlockUpdatePacket extends Packet {

    public int x, y, z;
    public long state;

    @Override public int id() { return Protocol.BLOCK_UPDATE; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.i32(x).i32(y).i32(z).i64(state);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        x = r.i32(); y = r.i32(); z = r.i32(); state = r.i64();
    }
}
