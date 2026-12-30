package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.block.LiquidProperties;

/** Water: fast flow, wide spread, forms sources, slightly dims light. */
public final class WaterBlock extends LiquidBlock {
    public WaterBlock() {
        super(LiquidProperties.builder()
                .tint(0.12f, 0.38f, 0.65f).tintStrength(0.45f)
                .moveFactor(0.5f)
                .damagePerTick(0f)
                .gravity(-2.0f).swimUpAccel(6.0f)
                .vyClamps(3.0f, -1.3f)
                .flowDelayTicks(4).spreadRange(7)
                .flowSpeed(2.0f)
                .formsSources(true)
                .build());
    }

    @Override public int lightOpacity() { return 2; }
    @Override public String soundGroup() { return "water"; }
}
