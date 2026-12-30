package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.block.Block;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.model.BlockModel;

/**
 * Log: has an axis. The model is the upright log (end grain top/bottom, bark
 * on the sides) rotated onto the axis it was placed on.
 */
public final class LogBlock extends Block {
    private BlockModel axisX;
    private BlockModel axisZ;

    @Override public boolean hasAxis() { return true; }
    @Override public boolean isBurnable() { return true; }
    @Override public String soundGroup() { return "wood"; }

    @Override protected void buildModels() {
        BlockModel m = baseModel();
        if (m == null) return;
        axisX = m.rotateZ(1);
        axisZ = m.rotateX(1);
    }

    @Override public BlockModel model(long state) {
        int axis = BlockState.logAxis(state);
        if (axis == BlockState.AXIS_X && axisX != null) return axisX;
        if (axis == BlockState.AXIS_Z && axisZ != null) return axisZ;
        return baseModel();
    }
}
