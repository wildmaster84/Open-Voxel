package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.block.Block;
import net.openvoxel.engine.world.block.BlockPlacement.BlockEditSink;
import net.openvoxel.engine.world.block.BlockPlacement.PlacementContext;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.model.BlockModel;

/** Door: needs two free cells, hinges from where it was clicked, right-click toggles open. */
public final class DoorBlock extends Block {
    private BlockModel[] variants;

    @Override public boolean occludesLight() { return false; }
    @Override public boolean isDoor() { return true; }
    @Override public boolean isBurnable() { return true; }
    @Override public String soundGroup() { return "wood"; }

    @Override protected void buildModels() {
        BlockModel m = baseModel();
        if (m == null) return;
        variants = new BlockModel[16];
        for (int facing = 0; facing < 4; facing++) {
            for (int hinge = 0; hinge < 2; hinge++) {
                for (int open = 0; open < 2; open++) {
                    variants[facing * 4 + hinge * 2 + open] =
                            m.doorPanel(facing, open == 1, hinge == 1);
                }
            }
        }
    }

    @Override public BlockModel model(long state) {
        if (variants == null) return baseModel();
        return variants[(BlockState.doorFacing(state) & 3) * 4
                + (BlockState.doorHinge(state) ? 2 : 0)
                + (BlockState.doorOpen(state) ? 1 : 0)];
    }

    @Override public boolean canPlaceAt(BlockEditSink world, int x, int y, int z) {
        return y + 1 < Chunk.HEIGHT
                && BlockState.typeId(world.getStateAt(x, y, z)) == BlockRegistry.AIR.getId()
                && BlockState.typeId(world.getStateAt(x, y + 1, z)) == BlockRegistry.AIR.getId();
    }

    @Override public long computePlacementState(PlacementContext ctx, long baseState) {
        return BlockState.asDoor(BlockState.make(getId()), ctx.playerFacing, false,
                hingeRightFromClick(ctx.playerFacing, ctx.fx, ctx.fz));
    }

    @Override public boolean onUse(BlockEditSink world, int x, int y, int z, long state) {
        world.setBlock(x, y, z, BlockState.withDoorOpen(state, !BlockState.doorOpen(state)));
        return true;
    }

    /** Which side the hinge sits on, from where the player clicked the door face. */
    public static boolean hingeRightFromClick(int facing, float fx, float fz) {
        final float dx = fx - 0.5f, dz = fz - 0.5f;
        switch (facing & 3) {
            case 0:  return dx < 0f;  // N: player looks +Z, right = -X
            case 1:  return dx > 0f;  // S: player looks -Z, right = +X
            case 2:  return dz < 0f;  // E: player looks -X, right = -Z
            default: return dz > 0f;  // W: player looks +X, right = +Z
        }
    }
}
