package net.openvoxel.engine.world.block;

/**
 * Placement + interaction contract between the engine's input loop and
 * per-block behavior hooks on {@link BlockType}. Lives in world.block so
 * the block registry owns its own rules; the engine adapts its Hit/camera
 * data into a {@link PlacementContext} and routes edits through a
 * {@link BlockEditSink} (singleplayer: local world; multiplayer: the
 * server-authoritative net path).
 */
public final class BlockPlacement {
    private BlockPlacement() {}

    /**
     * Everything a placement hook needs to know about the click: the
     * clicked face's normal (nx/ny/nz), the hit position within the block
     * (fx/fy/fz, [0..1]), and the player's facing (0=N, 1=S, 2=E, 3=W —
     * the BlockState.FACING_* convention, i.e. the direction the player
     * looks reversed, so placed blocks face them).
     */
    public static final class PlacementContext {
        public final int nx, ny, nz;
        public final float fx, fy, fz;
        public final int playerFacing;

        public PlacementContext(int nx, int ny, int nz,
                                float fx, float fy, float fz,
                                int playerFacing) {
            this.nx = nx; this.ny = ny; this.nz = nz;
            this.fx = fx; this.fy = fy; this.fz = fz;
            this.playerFacing = playerFacing;
        }
    }

    /** Read/write access to the world for block hooks. All coordinates
     *  are world-space; implementations handle chunk routing. */
    public interface BlockEditSink {
        /** Packed state at a cell; AIR state when out of range/unloaded. */
        long getStateAt(int x, int y, int z);
        /** Applies a packed state (BlockState.make(AIR) to clear). */
        void setBlock(int x, int y, int z, long state);
    }

    /** Placement target screening, applied by the engine before any hook
     *  runs. A block declares what it may replace when placed into a cell
     *  that already holds content (AIR is always allowed, implicitly):
     *  REPLACEABLE - non-solid content (liquids, plants, torches) may be
     *                overwritten. The default for most blocks.
     *  NOTHING     - never overwrites; the target cell must be air.
     *  Liquids declare NOTHING so a liquid can never be placed INTO a
     *  cell by overwriting content (that is a flow op, not a placement). */
    public enum ReplacePolicy { REPLACEABLE, NOTHING }

    /** Blocks the placement hook may be placed on top of (the block below
     *  must be one of these). Empty array = no restriction. Used by plants
     *  (dirt-family ground) and any block with a footing requirement. */
    public static BlockType[] placeableOn(BlockType type) {
        switch (type) {
            case FLOWER:
            case TALLGRASS:
                return new BlockType[] {
                    BlockType.DIRT, BlockType.GRASS, BlockType.SNOWY_GRASS
                };
            default:
                return new BlockType[0];
        }
    }

    /** What content this block may replace in its target cell (AIR is
     *  always allowed and not listed). Default: non-solid blocks. */
    public static ReplacePolicy replacePolicy(BlockType type) {
        switch (type) {
            case WATER:
            case LAVA:
                return ReplacePolicy.NOTHING;
            default:
                return ReplacePolicy.REPLACEABLE;
        }
    }

    /** Whether a held block may be placed into a cell that already holds
     *  `existing` (the adjacent-target screening the engine applies before
     *  the canPlaceAt hook). AIR is always placeable-into. Partial slabs
     *  keep their legacy special case (placing into a slab's empty half
     *  overwrote the slab since before the hook refactor). */
    public static boolean canReplaceInto(BlockType held, BlockType existing, long existingState) {
        if (existing == BlockType.AIR) return true;
        if (BlockPlacement.replacePolicy(held) == ReplacePolicy.NOTHING) return false;
        return !existing.isSolid()
                || (existing == BlockType.SLAB
                    && BlockState.slabKind(existingState) != BlockState.SLAB_KIND_DOUBLE);
    }

    /** Whether `type` may be placed with its footing at (x,y,z): the cell
     *  below must be one of placeableOn(type) when that list is non-empty.
     *  The engine calls this AFTER canPlaceAt so block-specific rules
     *  (doors needing two air cells) still get the first word. */
    public static boolean footingOk(BlockType type, BlockEditSink world, int x, int y, int z) {
        BlockType[] allowed = placeableOn(type);
        if (allowed.length == 0) return true;
        long belowState = world.getStateAt(x, y - 1, z);
        BlockType below = BlockType.fromId(BlockState.typeId(belowState));
        for (BlockType a : allowed) if (a == below) return true;
        return false;
    }

    /**
     * Hinge side from the click position within the cell, relative to the
     * player's view. facing: 0=N,1=S,2=E,3=W (the door's front, toward the
     * player). Player looks along -facing; their right vector is (-F)xU.
     * Clicking the left half of the cell puts the hinge on the left.
     */
    public static boolean doorHingeRightFromClick(int facing, float fx, float fz) {
        final float dx = fx - 0.5f, dz = fz - 0.5f;
        switch (facing & 3) {
            case 0:  return dx < 0f;  // N: player looks +Z, right = -X
            case 1:  return dx > 0f;  // S: player looks -Z, right = +X
            case 2:  return dz < 0f;  // E: player looks -X, right = -Z
            default: return dz > 0f;  // W: player looks +X, right = +Z
        }
    }
}
