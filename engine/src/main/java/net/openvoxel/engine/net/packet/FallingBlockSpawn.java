package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.entity.EntityType;
import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.world.block.Block;

// ENTITY_SPAWN tail for FALLING_BLOCK: the block state that is falling.
public final class FallingBlockSpawn extends SpawnPayload {

    public long blockState;

    @Override public int typeId() { return EntityType.FALLING_BLOCK.id; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.i64(blockState);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        blockState = r.i64();
    }
}
