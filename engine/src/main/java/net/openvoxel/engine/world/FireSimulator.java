package net.openvoxel.engine.world;

import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockTick;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.blocks.FireBlock;

import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import net.openvoxel.engine.world.block.Block;

public class FireSimulator implements BlockTick.Host {
    private static final int MAX_PER_TICK = 256;
    private static final int BUCKETS = 256;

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
    /** Per-cell burn state, handed to FireBlock through the tick. */
    private final Map<Cell, Object> data = new java.util.concurrent.ConcurrentHashMap<>();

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
        Block t = BlockRegistry.byId(BlockState.typeId(world.getState(x, y, z)));
        int delay = t.tickDelay();
        if (delay <= 0) return;
        int due = tickCount + delay;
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
        Block type = BlockRegistry.byId(BlockState.typeId(state));
        if (type != BlockRegistry.FIRE) {
            data.remove(cell);
            return;
        }
        Object burn = data.get(cell);
        if (burn == null) {
            burn = new FireBlock.Burn(ThreadLocalRandom.current()
                    .nextInt(FireBlock.MIN_BURN_TICKS, FireBlock.MAX_BURN_TICKS + 1), true);
            data.put(cell, burn);
        }
        type.onScheduledTick(new BlockTick(this, x, y, z, state, burn));
        if (BlockRegistry.byId(BlockState.typeId(world.getState(x, y, z))) != BlockRegistry.FIRE) {
            data.remove(cell);
        }
    }

    // ---- BlockTick.Host ----

    @Override public long stateAt(int x, int y, int z) { return world.getState(x, y, z); }

    @Override public boolean setState(int x, int y, int z, long state) {
        if (y < 0 || y >= Chunk.HEIGHT) return false;
        long old = world.getState(x, y, z);
        if (old == state) return false;
        if (!approver.allow(x, y, z, old, state)) return false;
        world.setBlock(x, y, z, new AbstractBlock(state));
        listener.onBlockChanged(x, y, z);
        return true;
    }

    @Override public void setData(int x, int y, int z, Object d) {
        Cell cell = new Cell(x, y, z);
        if (d == null) data.remove(cell);
        else data.put(cell, d);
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