package net.openvoxel.engine.world;

import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;
import net.openvoxel.engine.world.block.LiquidProperties;

import java.util.Map;

/**
 * MC-style liquid flow simulation, ticked by the world owner (the game
 * server — integrated or dedicated — never the client). Simulates EVERY
 * registered liquid (water, lava, future oils/acids) in one queue; each
 * liquid's flow delay and spread range come from its LiquidProperties.
 *
 * Levels: 0 = source, 1-7 = flowing (weaker with distance), plus a falling
 * flag for vertical columns (falling water keeps its level flowing down).
 * Non-source water continuously re-validates its support (fed from above or
 * from a stronger horizontal neighbor); losing it cascades decay through
 * scheduled neighbor re-ticks.
 *
 * Flow and decay both converge: spread raises levels toward 7, decay removes
 * cells, support recomputation only lowers levels. Scheduling is deduped per
 * cell, so the queue stays bounded.
 */
public class LiquidSimulator {
    /** Notified after every sim-driven block change (broadcast/remesh hook). */
    public interface BlockChangeListener {
        void onBlockChanged(int x, int y, int z);
    }

    /** Veto point for sim-driven changes (server plugin events). Return
     *  false to cancel the change. Default: allow everything. Called on the
     *  sim thread — must be fast and thread-safe. */
    public interface ChangeApprover {
        boolean allow(int x, int y, int z, long oldState, long newState);
    }

    private static final int MAX_PER_TICK = 512; // work bound per world tick

    /** Due-tick ring: tick() drains exactly one bucket — O(due), not
     *  O(backlog). Must exceed every liquid's flowDelayTicks by a wide
     *  margin (water 4, lava 30); entries with due==tickCount are the
     *  only ones a bucket can hold at drain time. */
    private static final int BUCKETS = 256;

    private static final int[][] HORIZONTAL = {{1,0,0},{-1,0,0},{0,0,1},{0,0,-1}};

    private final World world;
    private final BlockChangeListener listener;
    private volatile ChangeApprover approver = (x, y, z, o, n) -> true;
    // Dedup index: cell -> due tick. Object key, not bit packing: the old
    // MC-style 26-bit packing truncated past ±33M, and an (x,z)-only key
    // collapses cells in the same column (scheduleAround always queues
    // y-1/y/y+1 together). First schedule wins (putIfAbsent), exactly as
    // before — a re-schedule while queued keeps the earlier due tick.
    private final Map<Cell, Integer> index = new java.util.concurrent.ConcurrentHashMap<>();
    // The due cells themselves, bucketed by (due % BUCKETS) so tick()
    // never scans the backlog. Buckets are synchronized individually:
    // client reader threads schedule while the sim thread drains.
    @SuppressWarnings("unchecked")
    private final java.util.ArrayDeque<Cell>[] ring =
            new java.util.ArrayDeque[BUCKETS];
    {
        for (int i = 0; i < BUCKETS; i++) ring[i] = new java.util.ArrayDeque<>();
    }
    private volatile int tickCount = 0; // written by sim thread, read by scheduling threads

    public LiquidSimulator(World world, BlockChangeListener listener) {
        this.world = world;
        this.listener = listener;
    }

    public void setChangeApprover(ChangeApprover approver) {
        this.approver = approver != null ? approver : (x, y, z, o, n) -> true;
    }

    public void schedule(int x, int y, int z) {
        if (y < 1 || y >= Chunk.HEIGHT) return;
        // ONE lookup, not seven: only liquid cells ever need a tick —
        // process() is a no-op for anything else, and the sim schedules
        // every cell it fills, so a non-liquid queue entry could only ever
        // burn a process() call for nothing. The cell's own delay is the
        // right one: it processes itself.
        BlockType t = BlockType.fromId(BlockState.typeId(world.getState(x, y, z)));
        if (!t.isLiquid()) return;
        int due = tickCount + LiquidProperties.of(t.getId()).flowDelayTicks;
        Cell cell = new Cell(x, y, z);
        if (index.putIfAbsent(cell, due) != null) return; // already queued
        java.util.ArrayDeque<Cell> bucket = ring[due & (BUCKETS - 1)];
        synchronized (bucket) { bucket.addLast(cell); }
    }

    /** Call after any block edit: water in/around the cell re-evaluates. */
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
            index.remove(cell); // 1:1 with the bucket entry (putIfAbsent)
            if (processed++ < MAX_PER_TICK) {
                process(cell.x, cell.y, cell.z);
            } else {
                // Over the per-tick bound: carry the remainder into the
                // next tick's bucket instead of starving it for a full
                // ring wrap.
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
        long state = world.getState(x, y, z);
        BlockType self = BlockType.fromId(BlockState.typeId(state));
        if (!self.isLiquid()) return;
        LiquidProperties props = LiquidProperties.of(self.getId());
        // A source spreads to levels 1..spreadRange (MC: water 7, lava 3).
        int maxLevel = props.spreadRange;
        if (maxLevel < 1) maxLevel = 1;
        long liquidBase = BlockState.make(self.getId());
        int level = BlockState.waterLevel(state);
        boolean falling = BlockState.waterFalling(state);

        // MC source formation: flowing water over solid ground with 2+
        // adjacent sources becomes a source. This is what flattens pools.
        // Lava never forms sources (Java-edition rule) — without the gate a
        // pool of adjacent sources keeps converting its flow ring into new
        // sources and expands forever.
        if (!falling && level > 0 && props.formsSources && canFormSource(x, y, z, self)) {
            setState(x, y, z, liquidBase);
            level = 0;
            scheduleAround(x, y, z);
        }

        // Non-source water: recompute support. Also upgrades a cell when a
        // stronger flow reaches it through a path the flow rules missed.
        if (level > 0 || falling) {
            int support = supportLevel(x, y, z, self, maxLevel);
            if (support < 0) {
                setState(x, y, z, BlockState.make(BlockType.AIR.getId()));
                scheduleAround(x, y, z);
                return;
            }
            int nL = support & 0xFF;
            boolean nF = (support & 0x100) != 0;
            if (nL != level || nF != falling) {
                setState(x, y, z, BlockState.asWater(state, nL, nF));
                level = nL;
                falling = nF;
                scheduleAround(x, y, z);
            }
        }

        // Flow down (keeps level, marks falling), then spread sideways.
        if (y > 1) {
            long below = world.getState(x, y - 1, z);
            if (canFlowInto(below, level, self)) {
                setState(x, y - 1, z, BlockState.asWater(liquidBase, level, true));
                schedule(x, y - 1, z);
            }
        }
        if (level < maxLevel) {
            for (int[] d : HORIZONTAL) {
                int nx = x + d[0], nz = z + d[2];
                long ns = world.getState(nx, y, nz);
                if (canFlowInto(ns, level + 1, self)) {
                    setState(nx, y, nz, BlockState.asWater(liquidBase, level + 1, false));
                    schedule(nx, y, nz);
                }
            }
        }
    }

    /**
     * Best support for a non-source cell: packed (level | falling<<8), -1 if
     * unsupported. Water above feeds downward at its own level (falling);
     * a horizontal neighbor feeds at its level + 1.
     */
    private int supportLevel(int x, int y, int z, BlockType self, int maxLevel) {
        int best = Integer.MAX_VALUE;
        boolean bestFalling = false;

        long above = world.getState(x, y + 1, z);
        if (isLiquid(above, self)) {
            best = BlockState.waterLevel(above);
            bestFalling = true;
        }
        for (int[] d : HORIZONTAL) {
            long ns = world.getState(x + d[0], y, z + d[2]);
            if (!isLiquid(ns, self) || BlockState.waterFalling(ns)) continue;
            int offer = BlockState.waterLevel(ns) + 1;
            if (offer < best) { best = offer; bestFalling = false; }
        }
        if (best > maxLevel) return -1;
        return best | (bestFalling ? 0x100 : 0);
    }

    /** MC rule: solid block below + at least two horizontal source neighbors. */
    private boolean canFormSource(int x, int y, int z, BlockType self) {
        long below = world.getState(x, y - 1, z);
        BlockType bt = BlockType.fromId(BlockState.typeId(below));
        if (!bt.isSolid() || bt.isLiquid()) return false;
        int sources = 0;
        for (int[] d : HORIZONTAL) {
            long ns = world.getState(x + d[0], y, z + d[2]);
            if (isLiquid(ns, self) && !BlockState.waterFalling(ns) && BlockState.waterLevel(ns) == 0) {
                if (++sources >= 2) return true;
            }
        }
        return false;
    }

    /** Air and replaceable non-solids accept flow; weaker water gets upgraded. */
    private static boolean canFlowInto(long state, int newLevel, BlockType self) {
        BlockType t = BlockType.fromId(BlockState.typeId(state));
        if (t == self) return BlockState.waterLevel(state) > newLevel;
        return !t.isSolid() && !t.isLiquid();
    }

    /** Same-liquid check (water feeds water, lava feeds lava — never mixed). */
    private static boolean isLiquid(long state, BlockType self) {
        return BlockType.fromId(BlockState.typeId(state)) == self;
    }

    private void setState(int x, int y, int z, long state) {
        if (y < 0 || y >= Chunk.HEIGHT) return;
        long old = world.getState(x, y, z);
        if (old == state) return;
        if (!approver.allow(x, y, z, old, state)) return;
        world.setBlock(x, y, z, new AbstractBlock(state));
        listener.onBlockChanged(x, y, z);
    }

    /** Full-range cell key (int x/y/z — no bit budget, no truncation). */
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
