package net.openvoxel.engine.world.block;

import net.openvoxel.engine.physics.AABB;

public final class BlockPlacement {
    private BlockPlacement() {}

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

    public interface BlockEditSink {
        long getStateAt(int x, int y, int z);
        void setBlock(int x, int y, int z, long state);
    }

    public enum ReplacePolicy { REPLACEABLE, NOTHING }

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

    public static ReplacePolicy replacePolicy(BlockType type) {
        switch (type) {
            case WATER:
            case LAVA:
                return ReplacePolicy.NOTHING;
            default:
                return ReplacePolicy.REPLACEABLE;
        }
    }

    public static boolean canReplaceInto(BlockType held, BlockType existing, long existingState) {
        if (existing == BlockType.AIR) return true;
        if (existing.isLiquid() && held.isLiquid()) return true;
        if (BlockPlacement.replacePolicy(held) == ReplacePolicy.NOTHING) return false;
        return !existing.isSolid()
                || (existing == BlockType.SLAB
                    && BlockState.slabKind(existingState) != BlockState.SLAB_KIND_DOUBLE);
    }

    public static boolean footingOk(BlockType type, BlockEditSink world, int x, int y, int z) {
        BlockType[] allowed = placeableOn(type);
        if (allowed.length == 0) return true;
        long belowState = world.getStateAt(x, y - 1, z);
        BlockType below = BlockType.fromId(BlockState.typeId(belowState));
        for (BlockType a : allowed) if (a == below) return true;
        return false;
    }

    public static boolean cellBlocked(BlockEditSink world, int x, int y, int z) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    int bx = x + dx, by = y + dy, bz = z + dz;
                    long state = world.getStateAt(bx, by, bz);
                    BlockType type = BlockType.fromId(BlockState.typeId(state));
                    if (type == BlockType.AIR || type.isLiquid()) continue;
                    for (AABB box : type.getShape().collisionBoxes(state)) {
                        if (bx + box.maxX > x && bx + box.minX < x + 1
                                && by + box.maxY > y && by + box.minY < y + 1
                                && bz + box.maxZ > z && bz + box.minZ < z + 1) return true;
                    }
                }
            }
        }
        return false;
    }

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
