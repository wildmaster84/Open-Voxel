package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.world.block.Block;

// C to S: open the container block at this world position.
public final class OpenContainerPacket extends Packet {

    public int x, y, z;

    @Override public int id() { return Protocol.OPEN_CONTAINER; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.i32(x).i32(y).i32(z);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        x = r.i32(); y = r.i32(); z = r.i32();
    }
}
