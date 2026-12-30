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

    public static boolean canReplaceInto(Block held, Block existing, long existingState) {
        if (existing == BlockRegistry.AIR) return true;
        if (existing.isLiquid() && held.isLiquid()) return true;
        if (held.replacePolicy() == ReplacePolicy.NOTHING) return false;
        return !existing.isSolid()
                || (existing == BlockRegistry.SLAB
                    && BlockState.slabKind(existingState) != BlockState.SLAB_KIND_DOUBLE);
    }

    public static boolean footingOk(Block type, BlockEditSink world, int x, int y, int z) {
        Block[] allowed = type.placeableOn();
        if (allowed.length == 0) return true;
        long belowState = world.getStateAt(x, y - 1, z);
        Block below = BlockRegistry.byId(BlockState.typeId(belowState));
        for (Block a : allowed) if (a == below) return true;
        return false;
    }

    public static boolean cellBlocked(BlockEditSink world, int x, int y, int z) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    int bx = x + dx, by = y + dy, bz = z + dz;
                    long state = world.getStateAt(bx, by, bz);
                    Block type = BlockRegistry.byId(BlockState.typeId(state));
                    if (type == BlockRegistry.AIR || type.isLiquid()) continue;
                    for (AABB box : type.collisionBoxes(state)) {
                        if (bx + box.maxX > x && bx + box.minX < x + 1
                                && by + box.maxY > y && by + box.minY < y + 1
                                && bz + box.maxZ > z && bz + box.minZ < z + 1) return true;
                    }
                }
            }
        }
        return false;
    }
}
