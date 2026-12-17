package net.openvoxel.engine.world;

import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

public class AbstractBlock {
    private long state;
    private BlockType type;

    public enum Facing { NORTH, SOUTH, EAST, WEST }

    public AbstractBlock(long packedState) {
        this.state = packedState;
        this.type  = BlockType.fromId(BlockState.typeId(packedState));
    }

    public AbstractBlock(BlockType type) {
        this(BlockState.make(type.getId()));
    }

    public long getState() { return state; }

    public void setState(long newState) {
        this.state = newState;
        this.type = BlockType.fromId(BlockState.typeId(newState));
    }

    public BlockType getType() { return type; }

}