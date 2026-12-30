package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.block.Block;

/** Empty space: invisible, not solid, lets light through. */
public final class AirBlock extends Block {
    @Override public boolean occludesLight() { return false; }
    @Override public boolean isSolid() { return false; }
}
