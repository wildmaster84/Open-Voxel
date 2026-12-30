package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.block.Block;
import net.openvoxel.engine.world.block.BlockRegistry;

/** Flower / tall grass: not solid, burns, only sits on dirt, grass or snowy grass. */
public final class PlantBlock extends Block {
    @Override public boolean occludesLight() { return false; }
    @Override public boolean isSolid() { return false; }
    @Override public boolean isBurnable() { return true; }
    @Override public String soundGroup() { return "grass"; }

    @Override public Block[] placeableOn() {
        return new Block[] { BlockRegistry.DIRT, BlockRegistry.GRASS, BlockRegistry.SNOWY_GRASS };
    }
}
