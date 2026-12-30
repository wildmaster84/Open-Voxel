package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.block.Block;

/** Leaves: foliage, lets most light through, burns. */
public final class LeavesBlock extends Block {
    @Override public boolean occludesLight() { return false; }
    @Override public boolean isFoliage() { return true; }
    @Override public int lightOpacity() { return 1; }
    @Override public boolean isBurnable() { return true; }
    @Override public String soundGroup() { return "wood"; }
}
