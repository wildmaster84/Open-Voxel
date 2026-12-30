package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.block.Block;
import net.openvoxel.engine.world.block.BlockPlacement;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockTick;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.LiquidProperties;
import net.openvoxel.engine.world.block.RenderLayer;

/**
 * Shared flow behaviour for water and lava. Subclasses only supply their
 * {@link LiquidProperties} (flow speed, spread range, tint, damage, ...).
 */
public abstract class LiquidBlock extends Block {
    private static final int[][] HORIZONTAL = {{1,0,0},{-1,0,0},{0,0,1},{0,0,-1}};

    private final LiquidProperties props;

    protected LiquidBlock(LiquidProperties props) { this.props = props; }

    @Override public boolean isLiquid() { return true; }
    @Override public boolean isSolid() { return false; }
    @Override public LiquidProperties liquidProperties() { return props; }
    @Override public RenderLayer renderLayer() { return RenderLayer.TRANSLUCENT; }
    @Override public BlockPlacement.ReplacePolicy replacePolicy() {
        return BlockPlacement.ReplacePolicy.NOTHING;
    }
    @Override public int tickDelay() { return props.flowDelayTicks; }

    @Override public void onScheduledTick(BlockTick t) {
        final int x = t.x, y = t.y, z = t.z;
        final long state = t.state;
        final int maxLevel = Math.max(1, props.spreadRange);
        final long liquidBase = BlockState.make(getId());
        int level = BlockState.waterLevel(state);
        boolean falling = BlockState.waterFalling(state);

        if (!falling && level > 0 && props.formsSources && canFormSource(t, x, y, z)) {
            t.setState(x, y, z, liquidBase);
            level = 0;
            t.scheduleAround(x, y, z);
        }

        if (level > 0 || falling) {
            int support = supportLevel(t, x, y, z, maxLevel);
            if (support < 0) {
                t.setState(x, y, z, BlockRegistry.AIR_STATE);
                t.scheduleAround(x, y, z);
                return;
            }
            int nL = support & 0xFF;
            boolean nF = (support & 0x100) != 0;
            if (nL != level || nF != falling) {
                t.setState(x, y, z, BlockState.asWater(state, nL, nF));
                level = nL;
                falling = nF;
                t.scheduleAround(x, y, z);
            }
        }

        if (y > 1) {
            long below = t.stateAt(x, y - 1, z);
            if (canFlowInto(below, level)) {
                t.setState(x, y - 1, z, BlockState.asWater(liquidBase, level, true));
                t.schedule(x, y - 1, z);
            }
        }
        if (level < maxLevel) {
            for (int[] d : HORIZONTAL) {
                int nx = x + d[0], nz = z + d[2];
                long ns = t.stateAt(nx, y, nz);
                if (canFlowInto(ns, level + 1)) {
                    t.setState(nx, y, nz, BlockState.asWater(liquidBase, level + 1, false));
                    t.schedule(nx, y, nz);
                }
            }
        }
    }

    private int supportLevel(BlockTick t, int x, int y, int z, int maxLevel) {
        int best = Integer.MAX_VALUE;
        boolean bestFalling = false;

        long above = t.stateAt(x, y + 1, z);
        if (isSameLiquid(above)) {
            best = BlockState.waterLevel(above);
            bestFalling = true;
        }
        for (int[] d : HORIZONTAL) {
            long ns = t.stateAt(x + d[0], y, z + d[2]);
            if (!isSameLiquid(ns) || BlockState.waterFalling(ns)) continue;
            int offer = BlockState.waterLevel(ns) + 1;
            if (offer < best) { best = offer; bestFalling = false; }
        }
        if (best > maxLevel) return -1;
        return best | (bestFalling ? 0x100 : 0);
    }

    private boolean canFormSource(BlockTick t, int x, int y, int z) {
        long below = t.stateAt(x, y - 1, z);
        Block bt = BlockRegistry.byId(BlockState.typeId(below));
        if (!bt.isSolid() || bt.isLiquid()) return false;
        int sources = 0;
        for (int[] d : HORIZONTAL) {
            long ns = t.stateAt(x + d[0], y, z + d[2]);
            if (isSameLiquid(ns) && !BlockState.waterFalling(ns)
                    && BlockState.waterLevel(ns) == 0) {
                if (++sources >= 2) return true;
            }
        }
        return false;
    }

    private boolean canFlowInto(long state, int newLevel) {
        Block t = BlockRegistry.byId(BlockState.typeId(state));
        if (t == this) return BlockState.waterLevel(state) > newLevel;
        return !t.isSolid() && !t.isLiquid();
    }

    private boolean isSameLiquid(long state) {
        return BlockRegistry.byId(BlockState.typeId(state)) == this;
    }
}
