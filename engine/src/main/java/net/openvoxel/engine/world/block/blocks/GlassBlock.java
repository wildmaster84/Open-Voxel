package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.block.Block;
import net.openvoxel.engine.world.block.RenderLayer;

/** Glass: translucent, lets light through. */
public final class GlassBlock extends Block {
    @Override public RenderLayer renderLayer() { return RenderLayer.TRANSLUCENT; }
    @Override public boolean occludesLight() { return false; }
    @Override public String soundGroup() { return "glass"; }
}
