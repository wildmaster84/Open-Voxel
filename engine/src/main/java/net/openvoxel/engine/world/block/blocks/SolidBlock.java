package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.block.Block;

/** Plain full block: opaque, solid, nothing special. */
public class SolidBlock extends Block {
    private final String soundGroup;

    public SolidBlock() { this("stone"); }

    public SolidBlock(String soundGroup) { this.soundGroup = soundGroup; }

    @Override public String soundGroup() { return soundGroup; }
}
