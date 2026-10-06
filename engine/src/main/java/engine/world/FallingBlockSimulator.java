package engine.world;

import engine.world.block.BlockState;
import engine.world.block.BlockType;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Falling-block simulation (sand, gravel, and any future block whose type
 * declares isFallingBlock()), ticked by the world owner (the game server —
 * integrated or dedicated — never the client).
 *
 * The simulator computes the FULL drop distance in a single pass (scan
 * down through air/liquid/plants until solid ground), applies the edit
 * locally, and broadcasts ONLY the two final edits: source -> air and
 * destination -> block. The client never sees intermediate positions —
 * the block teleports. This keeps the wire cost O(1) per falling block
 * regardless of drop height, instead of O(height) broadcasts per tick.
 *
 * Same concurrency shape as LiquidSimulator: a concurrent pending map
 * written by client threads (scheduleAround after edits) and drained by
 * the sim thread, plus the shared ChangeApprover/listener hooks so
 * plugin vetoes and broadcasts work identically.
 */
public class FallingBlockSimulator {
    /** Describes a block about to fall: the server spawns a FallingBlockEntity
     *  and broadcasts it; the sim itself does NOT apply the edit. */
    public static class PendingFall {
        public final int x, y, z, landY;
        public final long state;
        PendingFall(int x, int y, int z, int landY, long state) {
            this.x = x; this.y = y; this.z = z;
            this.landY = landY; this.state = state;
        }
    }

    /** Drains falls computed this tick. Returns null when empty. */
    public java.util.List<PendingFall> drainPending() {
        if (pendingFalls.isEmpty()) return null;
        java.util.List<PendingFall> out = new java.util.ArrayList<>(pendingFalls);
        pendingFalls.clear();
        return out;
    }

    private final java.util.List<PendingFall> pendingFalls = new java.util.ArrayList<>();

    /** Notified after every sim-driven block change (broadcast/remesh hook). */
    public interface BlockChangeListener {
        void onBlockChanged(int x, int y, int z);
    }

    /** Veto point for sim-driven changes. Return false to cancel. Called
     *  on the sim thread — must be fast and thread-safe. */
    public interface ChangeApprover {
        boolean allow(int x, int y, int z, long oldState, long newState);
    }

    private static final int MAX_PER_TICK = 512; // work bound per world tick

    private final World world;
    private final BlockChangeListener listener;
    private volatile ChangeApprover approver = (x, y, z, o, n) -> true;
    /** packed pos -> due tick. Concurrent: edited by client threads, drained by sim. */
    private final Map<Long, Integer> pending = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile int tickCount = 0;

    public FallingBlockSimulator(World world, BlockChangeListener listener) {
        this.world = world;
        this.listener = listener;
    }

    public void setChangeApprover(ChangeApprover approver) {
        this.approver = approver != null ? approver : (x, y, z, o, n) -> true;
    }

    /** Schedule a cell for a fall check. Cheap no-op for non-falling content. */
    public void schedule(int x, int y, int z) {
        if (y < 1 || y >= Chunk.HEIGHT) return;
        long state = world.getState(x, y, z);
        if (!BlockType.fromId(BlockState.typeId(state)).isFallingBlock()) return;
        pending.putIfAbsent(pack(x, y, z), tickCount + 1);
    }

    /** Call after any block edit: the cell and its column neighbors
     *  re-evaluate. Scheduling is deduped per cell. */
    public void scheduleAround(int x, int y, int z) {
        schedule(x, y, z);
        schedule(x + 1, y, z); schedule(x - 1, y, z);
        schedule(x, y, z + 1); schedule(x, y, z - 1);
        // Both vertical neighbors: the block ABOVE the edit loses its
        // footing when the edit removes support (that starts a fall),
        // and the cell below may now be uncovered.
        schedule(x, y + 1, z);
        schedule(x, y - 1, z);
    }

    public void tick() {
        tickCount++;
        if (pending.isEmpty()) return;

        List<long[]> due = new ArrayList<>();
        Iterator<Map.Entry<Long, Integer>> it = pending.entrySet().iterator();
        while (it.hasNext() && due.size() < MAX_PER_TICK) {
            Map.Entry<Long, Integer> e = it.next();
            if (e.getValue() <= tickCount) {
                long p = e.getKey();
                due.add(new long[]{unpackX(p), unpackY(p), unpackZ(p)});
                it.remove();
            }
        }
        for (long[] pos : due) {
            process((int) pos[0], (int) pos[1], (int) pos[2]);
        }
    }

    /** Compute the full drop for one block. Instead of applying the edit
     *  immediately, queue a PendingFall — the server spawns an entity,
     *  broadcasts the fall, and places the block on landing. */
    private void process(int x, int y, int z) {
        long state = world.getState(x, y, z);
        BlockType self = BlockType.fromId(BlockState.typeId(state));
        if (!self.isFallingBlock()) return;
        if (y < 1) return; // bedrock floor: nothing falls out of the world

        // Scan down for the landing cell: the first solid block stops the fall.
        int landY = y;
        for (int dy = y - 1; dy >= 0; dy--) {
            long belowState = world.getState(x, dy, z);
            BlockType below = BlockType.fromId(BlockState.typeId(belowState));
            if (below.isSolid()) break;
            landY = dy;
        }
        if (landY == y) return; // supported — stays

        // Queue the fall; the server turns it into a falling-block entity.
        pendingFalls.add(new PendingFall(x, y, z, landY, state));
    }

    // 26 bits x, 26 bits z, 12 bits y (same packing as LiquidSimulator)
    private static long pack(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }
    private static int unpackX(long p) { return (int) (p >> 38); }
    private static int unpackY(long p) { return (int) (p & 0xFFF); }
    private static int unpackZ(long p) { return (int) ((p >> 12) & 0x3FFFFFF) << 6 >> 6; }
}
