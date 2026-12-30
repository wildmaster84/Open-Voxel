package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.block.Block;

/** Torch: not solid, glows. */
public final class TorchBlock extends Block {
    @Override public boolean occludesLight() { return false; }
    @Override public boolean isSolid() { return false; }
    @Override public int lightEmission() { return 14; }
}
