package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.block.Block;
import net.openvoxel.engine.world.block.BlockPlacement.BlockEditSink;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockTick;
import net.openvoxel.engine.world.block.BlockRegistry;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Fire: burns for a random number of ticks, spreads to burnable neighbours,
 * dies when it loses support or touches liquid.
 */
public final class FireBlock extends Block {
    public static final int SPREAD_DELAY_TICKS = 20;
    public static final int MIN_BURN_TICKS = 10;
    public static final int MAX_BURN_TICKS = 30;

    private static final int[][] HORIZONTAL = {{1,0,0},{-1,0,0},{0,0,1},{0,0,-1}};
    private static final int[][] NEIGHBOURS = {
            {1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}
    };

    /** Per-cell burn state, owned by the fire simulator and carried on the tick. */
    public static final class Burn {
        public int life;
        public final boolean spreads;
        public Burn(int life, boolean spreads) { this.life = life; this.spreads = spreads; }
    }

    @Override public boolean occludesLight() { return false; }
    @Override public boolean occludes(long state) { return false; }
    @Override public boolean isSolid() { return false; }
    @Override public int lightEmission() { return 15; }
    @Override public int tickDelay() { return SPREAD_DELAY_TICKS; }

    @Override public boolean canPlaceAt(BlockEditSink world, int x, int y, int z) {
        if (isSolidAt(world, x, y - 1, z)) return true;
        if (isSolidAt(world, x, y + 1, z)) return true;
        return isSolidAt(world, x + 1, y, z) || isSolidAt(world, x - 1, y, z)
                || isSolidAt(world, x, y, z + 1) || isSolidAt(world, x, y, z - 1);
    }

    @Override public void onScheduledTick(BlockTick t) {
        Burn burn = (Burn) t.data;
        if (touchesLiquid(t) || !hasSupport(t) || --burn.life <= 0) {
            extinguish(t);
            return;
        }
        if (burn.spreads) trySpread(t);
        t.schedule(t.x, t.y, t.z);
    }

    private void trySpread(BlockTick t) {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        final int x = t.x, y = t.y, z = t.z;
        int count = 0;
        for (int[] d : NEIGHBOURS) if (isBurnableAt(t, x + d[0], y + d[1], z + d[2])) count++;
        if (count > 0 && rnd.nextInt(3) != 0) {
            int pick = rnd.nextInt(count);
            for (int[] d : NEIGHBOURS) {
                int nx = x + d[0], ny = y + d[1], nz = z + d[2];
                if (!isBurnableAt(t, nx, ny, nz)) continue;
                if (pick-- > 0) continue;
                Block nt = t.blockAt(nx, ny, nz);
                if (t.setState(nx, ny, nz, BlockState.make(getId()))) {
                    t.setData(nx, ny, nz, new Burn(
                            rnd.nextInt(MIN_BURN_TICKS, MAX_BURN_TICKS + 1), nt.spreadsFire()));
                    t.schedule(nx, ny, nz);
                }
                break;
            }
            return;
        }
        int[] d = NEIGHBOURS[rnd.nextInt(NEIGHBOURS.length)];
        int nx = x + d[0], ny = y + d[1], nz = z + d[2];
        if (ny < 0 || ny >= Chunk.HEIGHT) return;
        if (t.blockAt(nx, ny, nz) != BlockRegistry.AIR) return;
        if (!hasBurnableNeighbour(t, nx, ny, nz)) return;
        if (!canPlaceAt(t.sink(), nx, ny, nz)) return;
        if (t.setState(nx, ny, nz, BlockState.make(getId()))) t.schedule(nx, ny, nz);
    }

    private void extinguish(BlockTick t) {
        t.setState(t.x, t.y, t.z, BlockRegistry.AIR_STATE);
        t.scheduleAround(t.x, t.y, t.z);
    }

    private boolean hasSupport(BlockTick t) {
        if (isSolid(t, t.x, t.y - 1, t.z)) return true;
        if (isSolid(t, t.x, t.y + 1, t.z)) return true;
        for (int[] d : HORIZONTAL) if (isSolid(t, t.x + d[0], t.y, t.z + d[2])) return true;
        return false;
    }

    private boolean touchesLiquid(BlockTick t) {
        for (int[] d : NEIGHBOURS) {
            int ny = t.y + d[1];
            if (ny < 0 || ny >= Chunk.HEIGHT) continue;
            if (t.blockAt(t.x + d[0], ny, t.z + d[2]).isLiquid()) return true;
        }
        return false;
    }

    private boolean hasBurnableNeighbour(BlockTick t, int x, int y, int z) {
        for (int[] d : NEIGHBOURS) {
            int ny = y + d[1];
            if (ny < 0 || ny >= Chunk.HEIGHT) continue;
            if (t.blockAt(x + d[0], ny, z + d[2]).isBurnable()) return true;
        }
        return false;
    }

    private boolean isBurnableAt(BlockTick t, int x, int y, int z) {
        if (y < 0 || y >= Chunk.HEIGHT) return false;
        return t.blockAt(x, y, z).isBurnable();
    }

    private boolean isSolid(BlockTick t, int x, int y, int z) {
        return t.blockAt(x, y, z).isSolid();
    }

    private static boolean isSolidAt(BlockEditSink world, int x, int y, int z) {
        return BlockRegistry.byId(BlockState.typeId(world.getStateAt(x, y, z))).isSolid();
    }
}
