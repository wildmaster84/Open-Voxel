package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.block.Block;

/**
 * Workstation: a wooden workbench. Solid (the model's collision boxes are the
 * tabletop, legs, shelf and drawer) but an open frame, so it must not occlude
 * its neighbours' faces or the light behind it.
 */
public final class WorkstationBlock extends Block {
    @Override public boolean occludesLight() { return false; }
    @Override public boolean occludes(long state) { return false; }
    @Override public String soundGroup() { return "wood"; }
}
