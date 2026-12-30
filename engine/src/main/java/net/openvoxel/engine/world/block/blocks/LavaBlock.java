package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.block.LiquidProperties;

/** Lava: slow, short spread, burns, glows. */
public final class LavaBlock extends LiquidBlock {
    public LavaBlock() {
        super(LiquidProperties.builder()
                .tint(0.75f, 0.25f, 0.05f).tintStrength(0.7f)
                .moveFactor(0.3f)
                .damagePerTick(1.0f)
                .gravity(-1.0f).swimUpAccel(2.5f)
                .vyClamps(1.5f, -0.8f)
                .flowDelayTicks(30).spreadRange(3)
                .flowSpeed(0.6f)
                .formsSources(false)
                .build());
    }

    @Override public boolean occludesLight() { return false; }
    @Override public int lightEmission() { return 15; }
    @Override public String soundGroup() { return "lava"; }
}
