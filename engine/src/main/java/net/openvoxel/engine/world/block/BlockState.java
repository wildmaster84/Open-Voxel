package net.openvoxel.engine.world.block;

/**
 * Packed block state: 12-bit type id + property bits, 64-bit (v3).
 *
 * LAYOUT v3 (since 2026-10-05) — widened from 32-bit v2 to 64-bit so the
 * property space never runs out. Every property still owns its own bits
 * (the v2 philosophy: no cross-type overloading, wrong-type reads return
 * harmless defaults). Bit positions are IDENTICAL to v2 for bits 0-26, so
 * a v2 int state widens losslessly: {@link #fromV2}.
 *
 *   bits  0-11 : type id (TYPE_BITS/TYPE_MASK) — 4096 types
 *   bits 12-13 : FACING  — stairs, doors, directional blocks (N/S/E/W)
 *   bit  14    : UPSIDE  — stairs/directional upside-down
 *   bits 15-17 : SLAB_KIND — 0 bottom, 1 top, 2 double, 3-6 vertical N/S/E/W
 *   bit  18    : DOOR_OPEN
 *   bit  19    : DOOR_UPPER (upper half of the two-block structure)
 *   bit  20    : DOOR_HINGE (false = left, true = right, seen from outside)
 *   bits 21-23 : LIQUID_LEVEL — 0 source, 1-7 flowing
 *   bit  24    : LIQUID_FALLING
 *   bits 25-26 : AXIS — logs: 0 Y, 1 X, 2 Z
 *   bits 27-63 : FREE — 37 bits of runway for future properties
 *                (crops, colors, snow layers, etc. — no reuse discipline
 *                needed; each new property just appends past AXIS_END)
 *
 * v1 (pre-2026-10-04) overloading is migrated by {@link #migrateV1};
 * v2 (2026-10-04..05) int layout by {@link #fromV2}.
 * See BlockSectionStorage.deserialize.
 */
public final class BlockState {
    private BlockState() {}

    public static final int TYPE_BITS  = 12;
    public static final long TYPE_MASK = (1L << TYPE_BITS) - 1;

    private static final int FACING_SHIFT  = 12;             // 2 bits
    private static final int UPSIDE_SHIFT  = 14;             // 1 bit
    private static final int SLAB_SHIFT    = 15;             // 3 bits
    private static final int DOOR_OPEN_SHIFT   = 18;         // 1 bit
    private static final int DOOR_UPPER_SHIFT  = 19;         // 1 bit
    private static final int DOOR_HINGE_SHIFT  = 20;         // 1 bit
    private static final int LIQUID_LEVEL_SHIFT   = 21;     // 3 bits
    private static final int LIQUID_FALLING_SHIFT = 24;     // 1 bit
    private static final int AXIS_SHIFT     = 25;            // 2 bits

    public static int typeId(long state) { return (int) (state & TYPE_MASK); }
    public static long make(int typeId)  { return typeId & TYPE_MASK; }

    // ---- facing (stairs, doors, directional blocks) ----

    public static final int FACING_NORTH = 0;
    public static final int FACING_SOUTH = 1;
    public static final int FACING_EAST  = 2;
    public static final int FACING_WEST  = 3;

    public static int facing(long state) { return (int) ((state >> FACING_SHIFT) & 0b11); }

    /** Returns the state with only the facing bits replaced. */
    public static long withFacing(long state, int facing) {
        return (state & ~(0b11L << FACING_SHIFT)) | ((long) (facing & 0b11) << FACING_SHIFT);
    }

    // ---- slabs ----

    public static final int SLAB_KIND_BOTTOM = 0;
    public static final int SLAB_KIND_TOP    = 1;
    public static final int SLAB_KIND_DOUBLE = 2;
    // Vertical slabs: facing direction = outward face of the slab panel
    public static final int SLAB_KIND_VERTICAL_NORTH = 3;
    public static final int SLAB_KIND_VERTICAL_SOUTH = 4;
    public static final int SLAB_KIND_VERTICAL_EAST  = 5;
    public static final int SLAB_KIND_VERTICAL_WEST  = 6;

    public static int slabKind(long state) { return (int) ((state >> SLAB_SHIFT) & 0b111); }
    public static long asSlab(long baseState, int kind) {
        if (kind < 0 || kind > 6) throw new IllegalArgumentException("slab kind out of range: " + kind);
        return (baseState & TYPE_MASK) | ((long) kind << SLAB_SHIFT);
    }

    /** The kind that fills the OTHER half of the same cell, or -1 if `kind`
     *  has no complement (double). Merging is only valid between complements:
     *  bottom+top, vertN+vertS, vertE+vertW. */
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

    // ---- stairs + directional blocks (same encoding) ----

    public static int stairsFacing(long state)    { return facing(state); }
    public static boolean stairsUpside(long state) { return ((state >> UPSIDE_SHIFT) & 0b1) != 0; }

    public static long asStairs(long baseState, int facing, boolean upsideDown) {
        long s = (baseState & TYPE_MASK);
        s |= (long) (facing & 0b11) << FACING_SHIFT;
        s |= (upsideDown ? 1L : 0L) << UPSIDE_SHIFT;
        return s;
    }

    /** Directional model blocks (pumpkin etc.): same bit layout as stairs.
     *  Kept as a separate entry point so stair-specific semantics never
     *  leak into non-stair blocks. */
    public static long asDirectional(long baseState, int facing, boolean upsideDown) {
        return asStairs(baseState, facing, upsideDown);
    }

    // ---- liquids ----

    public static int waterLevel(long state) { return (int) ((state >> LIQUID_LEVEL_SHIFT) & 0b111); }
    public static boolean waterFalling(long state) { return ((state >> LIQUID_FALLING_SHIFT) & 0b1) != 0; }
    public static long asWater(long baseState, int level, boolean falling) {
        if (level < 0 || level > 7) {
            throw new IllegalArgumentException("water level out of range: " + level
                    + " (asWater masks to 3 bits — 8 would silently become a SOURCE)");
        }
        long s = baseState & TYPE_MASK;
        s |= (long) (level & 0b111) << LIQUID_LEVEL_SHIFT;
        if (falling) s |= 1L << LIQUID_FALLING_SHIFT;
        return s;
    }

    /** Visual surface height of a liquid cell (fraction of the block).
     *  Single source shared by the mesher and the sim: falling = full,
     *  source = 0.96, flowing levels step down toward 0.12 at level 7.
     *  0.96 is a deliberate tuning constant (MC uses 8/9 ~= 0.888). */
    public static final float LIQUID_SOURCE_SURFACE = 0.96f;
    public static float liquidSurfaceHeight(long state) {
        if (waterFalling(state)) return 1.0f;
        int lvl = waterLevel(state);
        return (lvl == 0) ? LIQUID_SOURCE_SURFACE
                : (8f - lvl) / 8f * LIQUID_SOURCE_SURFACE;
    }

    // ---- doors ----

    /** The two halves of one door share facing+open+hinge; only the upper
     *  bit differs between the cells. */
    public static int doorFacing(long state) { return facing(state); }
    public static boolean doorOpen(long state)  { return ((state >> DOOR_OPEN_SHIFT) & 0b1) != 0; }
    public static boolean doorUpper(long state) { return ((state >> DOOR_UPPER_SHIFT) & 0b1) != 0; }
    public static boolean doorHinge(long state)  { return ((state >> DOOR_HINGE_SHIFT) & 0b1) != 0; }

    public static long asDoor(long baseState, int facing, boolean open, boolean upper) {
        return asDoor(baseState, facing, open, upper, false);
    }

    public static long asDoor(long baseState, int facing, boolean open, boolean upper, boolean hingeRight) {
        long s = (baseState & TYPE_MASK);
        s |= (long) (facing & 0b11) << FACING_SHIFT;
        s |= (open ? 1L : 0L) << DOOR_OPEN_SHIFT;
        s |= (upper ? 1L : 0L) << DOOR_UPPER_SHIFT;
        s |= (hingeRight ? 1L : 0L) << DOOR_HINGE_SHIFT;
        return s;
    }

    /** Same state with the open bit set/cleared (other bits preserved). */
    public static long withDoorOpen(long state, boolean open) {
        return open ? (state | (1L << DOOR_OPEN_SHIFT)) : (state & ~(1L << DOOR_OPEN_SHIFT));
    }

    // ---- log axis ----

    /** Axis the log runs along (0=Y, 1=X, 2=Z). Placement sets it from the
     *  clicked face (MC rule); terrain gen defaults to 0 = upright Y. */
    public static final int AXIS_Y = 0, AXIS_X = 1, AXIS_Z = 2;
    public static int logAxis(long state) { return (int) ((state >> AXIS_SHIFT) & 0b11); }
    public static long withAxis(long state, int axis) {
        if (axis < 0 || axis > 2) throw new IllegalArgumentException("axis out of range: " + axis);
        return (state & TYPE_MASK) | ((long) (axis & 0b11) << AXIS_SHIFT);
    }

    // ---- save migrations ----

    /**
     * Rewrites a v1-layout state (property bits overloaded per type) into
     * the current layout. Stairs and directional blocks kept their exact v1
     * encoding (facing 12-13, upside 14) so they pass through unchanged;
     * slabs, doors, liquids, and logs are re-encoded per type.
     */
    public static long migrateV1(int old) {
        final int type = old & (int) TYPE_MASK;
        if (type == 0) return 0L;
        final BlockType t = BlockType.fromId(type);
        if (t == BlockType.SLAB) {
            return asSlab(type, (old >> 12) & 0b111);
        }
        if (t == BlockType.DOOR || t == BlockType.DOOR_UPPER) {
            return asDoor(type,
                    (old >> 12) & 0b11,
                    ((old >> 14) & 1) != 0,
                    ((old >> 15) & 1) != 0,
                    ((old >> 16) & 1) != 0);
        }
        if (t.isLiquid()) {
            return asWater(type, (old >> 12) & 0b111, ((old >> 15) & 1) != 0);
        }
        if (t.hasAxis()) {
            return withAxis(type, (old >> 12) & 0b11);
        }
        // Stairs, directional blocks, and everything else: v1 only ever
        // used bits 12-14 for these (facing + upside), which are the same
        // in the current layout. Keep those bits, drop any stale higher bits.
        return old & 0x7FFF;
    }

    /**
     * Widens a v2 32-bit state (2026-10-04..05 layout) into the 64-bit v3
     * layout. Bit positions for 0-26 are identical, and v2 never used bits
     * 27-31, so this is a zero-extend. Sign extension is masked off for
     * safety even though bit 31 was always 0 in valid v2 states.
     */
    public static long fromV2(int v2) {
        return v2 & 0xFFFFFFFFL;
    }
}
