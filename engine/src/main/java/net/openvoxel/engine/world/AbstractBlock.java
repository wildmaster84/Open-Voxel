package net.openvoxel.engine.world;

import net.openvoxel.engine.world.block.Block;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;

/** A block state value paired with the {@link Block} that owns it. */
public class AbstractBlock {
    private long state;
    private Block block;

    public enum Facing { NORTH, SOUTH, EAST, WEST }

    public AbstractBlock(long packedState) {
        this.state = packedState;
        this.block = BlockRegistry.byId(BlockState.typeId(packedState));
    }

    public AbstractBlock(Block block) {
        this(BlockState.make(block.getId()));
    }

    public long getState() { return state; }

    public void setState(long newState) {
        this.state = newState;
        this.block = BlockRegistry.byId(BlockState.typeId(newState));
    }

    public Block getBlock() { return block; }
}
