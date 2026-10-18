package net.openvoxel.engine.world;

import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

/**
 * A block occurrence: a packed 64-bit state plus the BlockType it resolves to.
 * Cheap to create (two field writes), safe to allocate in hot loops.
 */
public class AbstractBlock {
    private long state;
    private BlockType type;

    /**
     * Visual facing used by the renderer/mesher. NOTE: a state facing of
     * FACING_EAST means "the block faces east", which visually rotates the
     * model so its FRONT points WEST — hence the inversion below. The two
     * conventions (state facing vs visual facing) are deliberately kept
     * distinct; this is the single sanctioned mapping between them.
     */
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