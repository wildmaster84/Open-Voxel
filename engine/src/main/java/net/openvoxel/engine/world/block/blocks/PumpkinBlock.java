package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.block.Block;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.model.BlockModel;

/** Pumpkin: faces the player, burns. */
public final class PumpkinBlock extends Block {
    private BlockModel[] variants;

    @Override public boolean isDirectional() { return true; }
    @Override public boolean isBurnable() { return true; }
    @Override public String soundGroup() { return "wood"; }

    @Override protected void buildModels() {
        BlockModel m = baseModel();
        if (m == null) return;
        variants = new BlockModel[8];
        for (int yaw = 0; yaw < 4; yaw++) {
            variants[yaw * 2] = m.rotated(yaw, false);
            variants[yaw * 2 + 1] = m.rotated(yaw, true);
        }
    }

    @Override public BlockModel model(long state) {
        if (variants == null) return baseModel();
        int f = BlockState.facing(state);
        int yaw = (f == BlockState.FACING_EAST) ? 1
                : (f == BlockState.FACING_SOUTH) ? 2
                : (f == BlockState.FACING_WEST) ? 3 : 0;
        return variants[yaw * 2 + (BlockState.stairsUpside(state) ? 1 : 0)];
    }
}
