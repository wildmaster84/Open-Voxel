package net.openvoxel.engine.world;

import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

public class FallingBlockSimulator {
	private static final int MAX_PER_TICK = 512;
    private final World world;
    private final BlockChangeListener listener;
    private volatile ChangeApprover approver = (x, y, z, o, n) -> true;
    private final Map<Cell, Integer> pending = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile int tickCount = 0;
	private final java.util.List<PendingFall> pendingFalls = new java.util.ArrayList<>();
	
    public static class PendingFall {
        public final int x, y, z, landY;
        public final long state;
        PendingFall(int x, int y, int z, int landY, long state) {
            this.x = x; this.y = y; this.z = z;
            this.landY = landY; this.state = state;
        }
    }

    public java.util.List<PendingFall> drainPending() {
        if (pendingFalls.isEmpty()) return null;
        java.util.List<PendingFall> out = new java.util.ArrayList<>(pendingFalls);
        pendingFalls.clear();
        return out;
    }

    public interface BlockChangeListener {
        void onBlockChanged(int x, int y, int z);
    }

    public interface ChangeApprover {
        boolean allow(int x, int y, int z, long oldState, long newState);
    }

    public FallingBlockSimulator(World world, BlockChangeListener listener) {
        this.world = world;
        this.listener = listener;
    }

    public void setChangeApprover(ChangeApprover approver) {
        this.approver = approver != null ? approver : (x, y, z, o, n) -> true;
    }

    public void schedule(int x, int y, int z) {
        if (y < 1 || y >= Chunk.HEIGHT) return;
        long state = world.getState(x, y, z);
        if (!BlockType.fromId(BlockState.typeId(state)).isFallingBlock()) return;
        pending.putIfAbsent(new Cell(x, y, z), tickCount + 1);
    }

    public void scheduleAround(int x, int y, int z) {
        schedule(x, y, z);
        schedule(x + 1, y, z); schedule(x - 1, y, z);
        schedule(x, y, z + 1); schedule(x, y, z - 1);
        schedule(x, y + 1, z);
        schedule(x, y - 1, z);
    }

    public void tick() {
        tickCount++;
        if (pending.isEmpty()) return;

        List<Cell> due = new ArrayList<>();
        Iterator<Map.Entry<Cell, Integer>> it = pending.entrySet().iterator();
        while (it.hasNext() && due.size() < MAX_PER_TICK) {
            Map.Entry<Cell, Integer> e = it.next();
            if (e.getValue() <= tickCount) {
                due.add(e.getKey());
                it.remove();
            }
        }
        for (Cell pos : due) {
            process(pos.x, pos.y, pos.z);
        }
    }

    private void process(int x, int y, int z) {
        long state = world.getState(x, y, z);
        BlockType self = BlockType.fromId(BlockState.typeId(state));
        if (!self.isFallingBlock()) return;
        if (y < 1) return;

        int landY = y;
        for (int dy = y - 1; dy >= 0; dy--) {
            long belowState = world.getState(x, dy, z);
            BlockType below = BlockType.fromId(BlockState.typeId(belowState));
            if (below.isSolid()) break;
            landY = dy;
        }
        if (landY == y) return;

        pendingFalls.add(new PendingFall(x, y, z, landY, state));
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