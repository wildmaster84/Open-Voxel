package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.Block;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;

/** Sand, gravel: falls straight down when the cell below is not solid. */
public class FallingBlock extends Block {
    private final String soundGroup;

    public FallingBlock(String soundGroup) { this.soundGroup = soundGroup; }

    @Override public boolean isFallingBlock() { return true; }
    @Override public String soundGroup() { return soundGroup; }
    @Override public int tickDelay() { return 1; }

    /** Lowest y this block falls to, or y when it is already supported. */
    public int landingY(World world, int x, int y, int z) {
        int landY = y;
        for (int dy = y - 1; dy >= 0; dy--) {
            Block below = BlockRegistry.byId(BlockState.typeId(world.getState(x, dy, z)));
            if (below.isSolid()) break;
            landY = dy;
        }
        return landY;
    }
}
