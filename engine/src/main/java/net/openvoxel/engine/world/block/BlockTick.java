package net.openvoxel.engine.world.block;

import net.openvoxel.engine.world.block.BlockPlacement.BlockEditSink;

/**
 * Handed to {@link Block#onScheduledTick} when a scheduled block tick fires.
 * Gives a block the world access it needs without exposing the simulator internals.
 */
public final class BlockTick {
    /** Implemented by the simulators. */
    public interface Host {
        long stateAt(int x, int y, int z);
        boolean setState(int x, int y, int z, long newState);
        void setData(int x, int y, int z, Object data);
        void schedule(int x, int y, int z);
        void scheduleAround(int x, int y, int z);
    }

    public final int x, y, z;
    public final long state;
    /** Per-cell payload owned by the simulator (e.g. fire's burn state). */
    public final Object data;

    private final Host host;
    private final BlockEditSink sink = new BlockEditSink() {
        @Override public long getStateAt(int sx, int sy, int sz) { return stateAt(sx, sy, sz); }
        @Override public void setBlock(int sx, int sy, int sz, long state) {
            setState(sx, sy, sz, state);
        }
    };

    public BlockTick(Host host, int x, int y, int z, long state, Object data) {
        this.host = host;
        this.x = x; this.y = y; this.z = z;
        this.state = state;
        this.data = data;
    }

    public long stateAt(int x, int y, int z) { return host.stateAt(x, y, z); }

    public Block blockAt(int x, int y, int z) {
        return BlockRegistry.byId(BlockState.typeId(host.stateAt(x, y, z)));
    }

    public boolean setState(int x, int y, int z, long newState) {
        return host.setState(x, y, z, newState);
    }

    /** Attach per-cell payload to another cell (e.g. the fire a fire just lit). */
    public void setData(int x, int y, int z, Object data) {
        host.setData(x, y, z, data);
    }

    public void schedule(int x, int y, int z) { host.schedule(x, y, z); }
    public void scheduleAround(int x, int y, int z) { host.scheduleAround(x, y, z); }

    /** Sink for block hooks that take a {@link BlockEditSink}. */
    public BlockEditSink sink() { return sink; }
}
