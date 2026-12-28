package net.openvoxel.engine.world;

import net.openvoxel.engine.world.block.BlockPlacement;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

public class FireSimulator {
    private static final int MAX_PER_TICK = 256;
    private static final int BUCKETS = 256;
    private static final int SPREAD_DELAY_TICKS = 20;
    private static final int MIN_BURN_TICKS = 10;
    private static final int MAX_BURN_TICKS = 30;
    private static final int[][] HORIZONTAL = {{1,0,0},{-1,0,0},{0,0,1},{0,0,-1}};
    private static final int[][] NEIGHBOURS = {
            {1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}
    };

    public interface BlockChangeListener {
        void onBlockChanged(int x, int y, int z);
    }

    public interface ChangeApprover {
        boolean allow(int x, int y, int z, long oldState, long newState);
    }

    private final World world;
    private final BlockChangeListener listener;
    private volatile ChangeApprover approver = (x, y, z, o, n) -> true;
    private final Map<Cell, Integer> index = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Cell, Burn> burns = new java.util.concurrent.ConcurrentHashMap<>();
    private final BlockPlacement.BlockEditSink sink = new BlockPlacement.BlockEditSink() {
        @Override public long getStateAt(int x, int y, int z) { return world.getState(x, y, z); }
        @Override public void setBlock(int x, int y, int z, long state) { setState(x, y, z, state); }
    };

    @SuppressWarnings("unchecked")
    private final java.util.ArrayDeque<Cell>[] ring =
            new java.util.ArrayDeque[BUCKETS];
    {
        for (int i = 0; i < BUCKETS; i++) ring[i] = new java.util.ArrayDeque<>();
    }
    private volatile int tickCount = 0;

    public FireSimulator(World world, BlockChangeListener listener) {
        this.world = world;
        this.listener = listener;
    }

    public void setChangeApprover(ChangeApprover approver) {
        this.approver = approver != null ? approver : (x, y, z, o, n) -> true;
    }

    public void schedule(int x, int y, int z) {
        if (y < 0 || y >= Chunk.HEIGHT) return;
        long state = world.getState(x, y, z);
        if (BlockType.fromId(BlockState.typeId(state)) != BlockType.FIRE) return;
        int due = tickCount + SPREAD_DELAY_TICKS;
        Cell cell = new Cell(x, y, z);
        if (index.putIfAbsent(cell, due) != null) return;
        java.util.ArrayDeque<Cell> bucket = ring[due & (BUCKETS - 1)];
        synchronized (bucket) { bucket.addLast(cell); }
    }

    public void scheduleAround(int x, int y, int z) {
        schedule(x, y, z);
        schedule(x + 1, y, z); schedule(x - 1, y, z);
        schedule(x, y + 1, z); schedule(x, y - 1, z);
        schedule(x, y, z + 1); schedule(x, y, z - 1);
    }

    public void tick() {
        tickCount++;
        java.util.ArrayDeque<Cell> bucket = ring[tickCount & (BUCKETS - 1)];
        int processed = 0;
        for (;;) {
            Cell cell;
            synchronized (bucket) { cell = bucket.pollFirst(); }
            if (cell == null) break;
            index.remove(cell);
            if (processed++ < MAX_PER_TICK) {
                process(cell.x, cell.y, cell.z);
            } else {
                java.util.ArrayDeque<Cell> next = ring[(tickCount + 1) & (BUCKETS - 1)];
                synchronized (next) {
                    next.addLast(cell);
                    synchronized (bucket) {
                        for (Cell rest; (rest = bucket.pollFirst()) != null;)
                            next.addLast(rest);
                    }
                }
                break;
            }
        }
    }

    private void process(int x, int y, int z) {
        Cell cell = new Cell(x, y, z);
        long state = world.getState(x, y, z);
        if (BlockType.fromId(BlockState.typeId(state)) != BlockType.FIRE) {
            burns.remove(cell);
            return;
        }
        Burn burn = burns.get(cell);
        if (burn == null) {
            burn = new Burn(ThreadLocalRandom.current()
                    .nextInt(MIN_BURN_TICKS, MAX_BURN_TICKS + 1), true);
            burns.put(cell, burn);
        }

        if (touchesLiquid(x, y, z) || !hasSupport(x, y, z) || --burn.life <= 0) {
            extinguish(x, y, z);
            return;
        }
        if (burn.spreads) trySpread(x, y, z);
        schedule(x, y, z);
    }

    private void trySpread(int x, int y, int z) {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        int count = 0;
        for (int[] d : NEIGHBOURS) if (isBurnableAt(x + d[0], y + d[1], z + d[2])) count++;
        if (count > 0 && rnd.nextInt(3) != 0) {
            int pick = rnd.nextInt(count);
            for (int[] d : NEIGHBOURS) {
                int nx = x + d[0], ny = y + d[1], nz = z + d[2];
                if (!isBurnableAt(nx, ny, nz)) continue;
                if (pick-- > 0) continue;
                BlockType nt = BlockType.fromId(BlockState.typeId(world.getState(nx, ny, nz)));
                if (setState(nx, ny, nz, BlockState.make(BlockType.FIRE.getId()))) {
                    burns.put(new Cell(nx, ny, nz), new Burn(
                            rnd.nextInt(MIN_BURN_TICKS, MAX_BURN_TICKS + 1), nt.spreadsFire()));
                    schedule(nx, ny, nz);
                }
                break;
            }
            return;
        }
        int[] d = NEIGHBOURS[rnd.nextInt(NEIGHBOURS.length)];
        int nx = x + d[0], ny = y + d[1], nz = z + d[2];
        if (ny < 0 || ny >= Chunk.HEIGHT) return;
        if (BlockType.fromId(BlockState.typeId(world.getState(nx, ny, nz))) != BlockType.AIR) return;
        if (!hasBurnableNeighbour(nx, ny, nz)) return;
        if (!BlockType.FIRE.canPlaceAt(sink, nx, ny, nz)) return;
        if (setState(nx, ny, nz, BlockState.make(BlockType.FIRE.getId()))) schedule(nx, ny, nz);
    }

    private void extinguish(int x, int y, int z) {
        setState(x, y, z, BlockState.make(BlockType.AIR.getId()));
        burns.remove(new Cell(x, y, z));
        scheduleAround(x, y, z);
    }

    private boolean hasSupport(int x, int y, int z) {
        if (isSolid(x, y - 1, z)) return true;
        if (isSolid(x, y + 1, z)) return true;
        for (int[] d : HORIZONTAL) if (isSolid(x + d[0], y, z + d[2])) return true;
        return false;
    }

    private boolean touchesLiquid(int x, int y, int z) {
        for (int[] d : NEIGHBOURS) {
            int ny = y + d[1];
            if (ny < 0 || ny >= Chunk.HEIGHT) continue;
            if (BlockType.fromId(BlockState.typeId(
                    world.getState(x + d[0], ny, z + d[2]))).isLiquid()) return true;
        }
        return false;
    }

    private boolean hasBurnableNeighbour(int x, int y, int z) {
        for (int[] d : NEIGHBOURS) {
            int ny = y + d[1];
            if (ny < 0 || ny >= Chunk.HEIGHT) continue;
            if (BlockType.fromId(BlockState.typeId(
                    world.getState(x + d[0], ny, z + d[2]))).isBurnable()) return true;
        }
        return false;
    }

    private boolean isBurnableAt(int x, int y, int z) {
        if (y < 0 || y >= Chunk.HEIGHT) return false;
        return BlockType.fromId(BlockState.typeId(world.getState(x, y, z))).isBurnable();
    }

    private boolean isSolid(int x, int y, int z) {
        return BlockType.fromId(BlockState.typeId(world.getState(x, y, z))).isSolid();
    }

    private boolean setState(int x, int y, int z, long state) {
        if (y < 0 || y >= Chunk.HEIGHT) return false;
        long old = world.getState(x, y, z);
        if (old == state) return false;
        if (!approver.allow(x, y, z, old, state)) return false;
        world.setBlock(x, y, z, new AbstractBlock(state));
        listener.onBlockChanged(x, y, z);
        return true;
    }

    private static final class Burn {
        int life;
        final boolean spreads;
        Burn(int life, boolean spreads) { this.life = life; this.spreads = spreads; }
    }

    private static final class Cell {
        final int x, y, z;
        Cell(int x, int y, int z) { this.x = x; this.y = y; this.z = z; }
        @Override public boolean equals(Object o) {
            if (!(o instanceof Cell)) return false;
            Cell c = (Cell) o;
            return x == c.x && y == c.y && z == c.z;
        }
        @Override public int hashCode() {
            return (x * 0x9E3779B1) ^ (z * 0x85EBCA6B) ^ (y * 0xC2B2AE35);
        }
    }
}
