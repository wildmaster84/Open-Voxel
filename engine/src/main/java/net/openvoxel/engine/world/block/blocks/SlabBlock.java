package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.block.Block;
import net.openvoxel.engine.world.block.BlockPlacement.BlockEditSink;
import net.openvoxel.engine.world.block.BlockPlacement.PlacementContext;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.model.BlockModel;

/** Half block in any of the 6 orientations; placing a slab into a matching slab makes a double. */
public final class SlabBlock extends Block {
    private BlockModel[] variants;

    @Override public boolean occludesLight() { return false; }

    @Override protected void buildModels() {
        BlockModel m = baseModel();
        if (m == null) return;
        variants = new BlockModel[7];
        variants[BlockState.SLAB_KIND_BOTTOM] = m.cut(0, 0, 0, 1, 0.5, 1);
        variants[BlockState.SLAB_KIND_TOP] = m.cut(0, 0.5, 0, 1, 1, 1);
        variants[BlockState.SLAB_KIND_DOUBLE] = m;
        variants[BlockState.SLAB_KIND_VERTICAL_NORTH] = m.cut(0, 0, 0, 1, 1, 0.5);
        variants[BlockState.SLAB_KIND_VERTICAL_SOUTH] = m.cut(0, 0, 0.5, 1, 1, 1);
        variants[BlockState.SLAB_KIND_VERTICAL_EAST] = m.cut(0.5, 0, 0, 1, 1, 1);
        variants[BlockState.SLAB_KIND_VERTICAL_WEST] = m.cut(0, 0, 0, 0.5, 1, 1);
    }

    @Override public BlockModel model(long state) {
        if (variants == null) return baseModel();
        int kind = BlockState.slabKind(state);
        return (kind >= 0 && kind < variants.length) ? variants[kind] : baseModel();
    }

    @Override public long computePlacementState(PlacementContext ctx, long baseState) {
        final int slabKind;
        if (ctx.ny == +1) {
            slabKind = BlockState.SLAB_KIND_BOTTOM;
        } else if (ctx.ny == -1) {
            slabKind = BlockState.SLAB_KIND_TOP;
        } else if (ctx.nx == +1) {
            slabKind = BlockState.SLAB_KIND_VERTICAL_WEST;
        } else if (ctx.nx == -1) {
            slabKind = BlockState.SLAB_KIND_VERTICAL_EAST;
        } else if (ctx.nz == +1) {
            slabKind = BlockState.SLAB_KIND_VERTICAL_NORTH;
        } else {
            slabKind = BlockState.SLAB_KIND_VERTICAL_SOUTH;
        }
        return BlockState.asSlab(BlockState.make(getId()), slabKind);
    }

    @Override public long placeIntoExisting(BlockEditSink world, int x, int y, int z,
                                            long existingState, PlacementContext ctx) {
        if (BlockState.typeId(existingState) != getId()) return -1;
        final int kind = BlockState.slabKind(existingState);
        final int axis;
        final boolean emptyHigh;
        switch (kind) {
            case BlockState.SLAB_KIND_BOTTOM:        axis = 1; emptyHigh = true;  break;
            case BlockState.SLAB_KIND_TOP:           axis = 1; emptyHigh = false; break;
            case BlockState.SLAB_KIND_VERTICAL_WEST: axis = 0; emptyHigh = true;  break;
            case BlockState.SLAB_KIND_VERTICAL_EAST: axis = 0; emptyHigh = false; break;
            case BlockState.SLAB_KIND_VERTICAL_NORTH: axis = 2; emptyHigh = true;  break;
            case BlockState.SLAB_KIND_VERTICAL_SOUTH: axis = 2; emptyHigh = false; break;
            default: return -1;
        }
        final int n  = (axis == 0) ? ctx.nx : (axis == 1) ? ctx.ny : ctx.nz;
        final float f = (axis == 0) ? ctx.fx : (axis == 1) ? ctx.fy : ctx.fz;
        final boolean inEmpty = (n == (emptyHigh ? +1 : -1))
                || (emptyHigh ? f > 0.5f : f < 0.5f);
        if (!inEmpty) return -1;
        return BlockState.asSlab(BlockState.make(getId()), BlockState.SLAB_KIND_DOUBLE);
    }
}
