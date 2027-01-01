package net.openvoxel.engine.rendering;

import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.Block;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.BlockState;

/** Immersion is based on the rendered eye, not the player's feet or merely
 *  the integer block cell. Match the mesher's lowered/flowing top surface. */
final class LiquidView {
    private LiquidView() {}

    static Block at(World world, double x, double y, double z) {
        int bx = (int)Math.floor(x), by = (int)Math.floor(y), bz = (int)Math.floor(z);
        long state = world.getState(bx, by, bz);
        Block liquid = BlockRegistry.byId(BlockState.typeId(state));
        if (!liquid.isLiquid()) return null;
        Block above = BlockRegistry.byId(BlockState.typeId(world.getState(bx, by+1, bz)));
        double height = above.isLiquid() ? 1.0 : BlockState.liquidSurfaceHeight(state);
        return y - by < height ? liquid : null;
    }

    static float depth(World world, Block liquid, double x, double y, double z) {
        if (liquid == null) return 0f;
        int bx = (int)Math.floor(x), by = (int)Math.floor(y), bz = (int)Math.floor(z);
        int top = by;
        while (top < by + 8 && BlockState.typeId(world.getState(bx, top+1, bz)) == liquid.getId()) top++;
        long state = world.getState(bx, top, bz);
        return (float)Math.max(0.0, top + BlockState.liquidSurfaceHeight(state) - y);
    }
}
