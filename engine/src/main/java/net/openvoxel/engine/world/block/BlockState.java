package net.openvoxel.engine.world.block;

public final class BlockState {
    private BlockState() {}

    public static final int TYPE_BITS  = 12;
    public static final long TYPE_MASK = (1L << TYPE_BITS) - 1;

    private static final int FACING_SHIFT  = 12;             // 2 bits
    private static final int UPSIDE_SHIFT  = 14;             // 1 bit
    private static final int SLAB_SHIFT    = 15;             // 3 bits
    private static final int DOOR_OPEN_SHIFT   = 18;         // 1 bit
    private static final int DOOR_HINGE_SHIFT  = 20;         // 1 bit
    private static final int LIQUID_LEVEL_SHIFT   = 21;     // 3 bits
    private static final int LIQUID_FALLING_SHIFT = 24;     // 1 bit
    private static final int AXIS_SHIFT     = 25;            // 2 bits
    /** Generic per-cell data for data-driven (plugin) blocks: growth stage,
     *  variant index, anything the block's owner defines. 8 bits, 0..255. */
    private static final int DATA_SHIFT     = 27;            // 8 bits

    public static int typeId(long state) { return (int) (state & TYPE_MASK); }
    public static long make(int typeId)  { return typeId & TYPE_MASK; }

    public static final int FACING_NORTH = 0;
    public static final int FACING_SOUTH = 1;
    public static final int FACING_EAST  = 2;
    public static final int FACING_WEST  = 3;

    public static int facing(long state) { return (int) ((state >> FACING_SHIFT) & 0b11); }

    public static long withFacing(long state, int facing) {
        return (state & ~(0b11L << FACING_SHIFT)) | ((long) (facing & 0b11) << FACING_SHIFT);
    }
	
    public static final int SLAB_KIND_BOTTOM = 0;
    public static final int SLAB_KIND_TOP    = 1;
    public static final int SLAB_KIND_DOUBLE = 2;
    public static final int SLAB_KIND_VERTICAL_NORTH = 3;
    public static final int SLAB_KIND_VERTICAL_SOUTH = 4;
    public static final int SLAB_KIND_VERTICAL_EAST  = 5;
    public static final int SLAB_KIND_VERTICAL_WEST  = 6;

    public static int slabKind(long state) { return (int) ((state >> SLAB_SHIFT) & 0b111); }
    public static long asSlab(long baseState, int kind) {
        if (kind < 0 || kind > 6) throw new IllegalArgumentException("slab kind out of range: " + kind);
        return (baseState & TYPE_MASK) | ((long) kind << SLAB_SHIFT);
    }

    public static int slabComplement(int kind) {
        switch (kind) {
            case SLAB_KIND_BOTTOM:            return SLAB_KIND_TOP;
            case SLAB_KIND_TOP:               return SLAB_KIND_BOTTOM;
            case SLAB_KIND_VERTICAL_NORTH:    return SLAB_KIND_VERTICAL_SOUTH;
            case SLAB_KIND_VERTICAL_SOUTH:    return SLAB_KIND_VERTICAL_NORTH;
            case SLAB_KIND_VERTICAL_EAST:     return SLAB_KIND_VERTICAL_WEST;
            case SLAB_KIND_VERTICAL_WEST:     return SLAB_KIND_VERTICAL_EAST;
            default: return -1;
        }
    }

    public static int stairsFacing(long state)    { return facing(state); }
    public static boolean stairsUpside(long state) { return ((state >> UPSIDE_SHIFT) & 0b1) != 0; }

    public static long asStairs(long baseState, int facing, boolean upsideDown) {
        long s = (baseState & TYPE_MASK);
        s |= (long) (facing & 0b11) << FACING_SHIFT;
        s |= (upsideDown ? 1L : 0L) << UPSIDE_SHIFT;
        return s;
    }

    public static long asDirectional(long baseState, int facing, boolean upsideDown) {
        return asStairs(baseState, facing, upsideDown);
    }

    public static int waterLevel(long state) { return (int) ((state >> LIQUID_LEVEL_SHIFT) & 0b111); }
    public static boolean waterFalling(long state) { return ((state >> LIQUID_FALLING_SHIFT) & 0b1) != 0; }
    public static long asWater(long baseState, int level, boolean falling) {
        if (level < 0 || level > 7) {
            throw new IllegalArgumentException("water level out of range: " + level
                    + " (asWater masks to 3 bits - 8 would silently become a SOURCE)");
        }
        long s = baseState & TYPE_MASK;
        s |= (long) (level & 0b111) << LIQUID_LEVEL_SHIFT;
        if (falling) s |= 1L << LIQUID_FALLING_SHIFT;
        return s;
    }

    public static final float LIQUID_SOURCE_SURFACE = 0.96f;
    public static float liquidSurfaceHeight(long state) {
        if (waterFalling(state)) return 1.0f;
        int lvl = waterLevel(state);
        return (lvl == 0) ? LIQUID_SOURCE_SURFACE
                : (8f - lvl) / 8f * LIQUID_SOURCE_SURFACE;
    }

    public static int doorFacing(long state) { return facing(state); }
    public static boolean doorOpen(long state)  { return ((state >> DOOR_OPEN_SHIFT) & 0b1) != 0; }
    public static boolean doorHinge(long state)  { return ((state >> DOOR_HINGE_SHIFT) & 0b1) != 0; }

    public static long asDoor(long baseState, int facing, boolean open, boolean hingeRight) {
        long s = (baseState & TYPE_MASK);
        s |= (long) (facing & 0b11) << FACING_SHIFT;
        s |= (open ? 1L : 0L) << DOOR_OPEN_SHIFT;
        s |= (hingeRight ? 1L : 0L) << DOOR_HINGE_SHIFT;
        return s;
    }

    public static long withDoorOpen(long state, boolean open) {
        return open ? (state | (1L << DOOR_OPEN_SHIFT)) : (state & ~(1L << DOOR_OPEN_SHIFT));
    }

    public static final int AXIS_Y = 0, AXIS_X = 1, AXIS_Z = 2;
    public static int logAxis(long state) { return (int) ((state >> AXIS_SHIFT) & 0b11); }
    public static long withAxis(long state, int axis) {
        if (axis < 0 || axis > 2) throw new IllegalArgumentException("axis out of range: " + axis);
        return (state & TYPE_MASK) | ((long) (axis & 0b11) << AXIS_SHIFT);
    }

    // ---- generic data (data-driven blocks) ----

    public static final int DATA_MAX = 0xFF;

    public static int data(long state) { return (int) ((state >> DATA_SHIFT) & 0xFFL); }

    public static long withData(long state, int data) {
        if (data < 0 || data > DATA_MAX) {
            throw new IllegalArgumentException("block data out of range: " + data);
        }
        return (state & ~(0xFFL << DATA_SHIFT)) | ((long) data << DATA_SHIFT);
    }

    public static long migrateV1(int old) {
        final int type = old & (int) TYPE_MASK;
        if (type == 0) return 0L;
        final Block t = BlockRegistry.byId(type);
        if (t == BlockRegistry.SLAB) {
            return asSlab(type, (old >> 12) & 0b111);
        }
        if (t == BlockRegistry.DOOR) {
            return asDoor(type,
                    (old >> 12) & 0b11,
                    ((old >> 14) & 1) != 0,
                    ((old >> 16) & 1) != 0);
        }
        if (t.isLiquid()) {
            return asWater(type, (old >> 12) & 0b111, ((old >> 15) & 1) != 0);
        }
        if (t.hasAxis()) {
            return withAxis(type, (old >> 12) & 0b11);
        }

        return old & 0x7FFF;
    }

    public static long fromV2(int v2) {
        return v2 & 0xFFFFFFFFL;
    }
}
