package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.world.block.Block;
import net.openvoxel.engine.world.block.BlockPlacement.PlacementContext;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.model.BlockModel;

import java.util.ArrayList;
import java.util.List;

/**
 * Stairs: facing follows the player, upside-down when placed on a ceiling, and
 * the shape bends into inner/outer corners against a neighbouring stair.
 */
public final class StairsBlock extends Block {
    public static final int STRAIGHT = 0, INNER = 1, OUTER = 2;

    /** Stair facing -> the face index pointing the same way. */
    private static final int[] FACING_TO_FACE = {4, 5, 3, 2};

    private BlockModel[] variants;

    @Override public boolean occludesLight() { return false; }

    @Override protected void buildModels() {
        BlockModel m = baseModel();
        if (m == null) return;
        variants = new BlockModel[4 * 2 * 3 * 4];
        for (int facing = 0; facing < 4; facing++) {
            for (int upside = 0; upside < 2; upside++) {
                for (int kind = 0; kind < 3; kind++) {
                    for (int side = 0; side < 4; side++) {
                        variants[index(facing, upside == 1, kind, side)] =
                                buildStair(m, facing, upside == 1, kind, side);
                    }
                }
            }
        }
    }

    private static int index(int facing, boolean upside, int kind, int side) {
        return ((facing & 3) * 2 + (upside ? 1 : 0)) * 12 + kind * 4 + (side & 3);
    }

    private static BlockModel buildStair(BlockModel cube, int facing, boolean upside,
                                         int kind, int side) {
        float by0 = upside ? 0.5f : 0f, by1 = upside ? 1f : 0.5f;   // base slab
        float sy0 = upside ? 0f : 0.5f, sy1 = upside ? 0.5f : 1f;   // step boxes
        List<float[]> steps = stepBoxes(facing, kind, side);
        BlockModel[] parts = new BlockModel[steps.size() + 1];
        parts[0] = cube.cut(0, by0, 0, 1, by1, 1);
        for (int i = 0; i < steps.size(); i++) {
            float[] b = steps.get(i);
            parts[i + 1] = cube.cut(b[0], sy0, b[1], b[2], sy1, b[3]);
        }
        return BlockModel.union(parts);
    }

    /** Step boxes as {x0, z0, x1, z1}; the base slab is always full width. */
    private static List<float[]> stepBoxes(int facing, int kind, int side) {
        int back = facing ^ 1;
        List<float[]> steps = new ArrayList<>(2);
        switch (kind) {
            case INNER:
                steps.add(halfBox(back));
                steps.add(intersect(halfBox(facing), halfBox(side)));
                break;
            case OUTER:
                steps.add(intersect(halfBox(back), halfBox(side)));
                break;
            default:
                steps.add(halfBox(back));
                break;
        }
        return steps;
    }

    private static float[] halfBox(int dir) {
        switch (dir & 3) {
            case 0:  return new float[]{0f,   0f,   1f,   0.5f}; // N: z 0..0.5
            case 1:  return new float[]{0f,   0.5f, 1f,   1f  }; // S: z 0.5..1
            case 2:  return new float[]{0.5f, 0f,   1f,   1f  }; // E: x 0.5..1
            default: return new float[]{0f,   0f,   0.5f, 1f  }; // W: x 0..0.5
        }
    }

    private static float[] intersect(float[] a, float[] b) {
        return new float[]{Math.max(a[0], b[0]), Math.max(a[1], b[1]),
                           Math.min(a[2], b[2]), Math.min(a[3], b[3])};
    }

    @Override public BlockModel model(long state) {
        return variant(BlockState.stairsFacing(state), BlockState.stairsUpside(state), STRAIGHT, 0);
    }

    @Override public BlockModel model(Neighbors neighbors, long state) {
        int[] ks = resolve(neighbors, state);
        return variant(BlockState.stairsFacing(state), BlockState.stairsUpside(state), ks[0], ks[1]);
    }

    private BlockModel variant(int facing, boolean upside, int kind, int side) {
        if (variants == null) return baseModel();
        return variants[index(facing, upside, kind, side)];
    }

    /** Corner shape of a stair against its neighbours: {kind, side}. */
    public static int[] resolve(Neighbors nb, long state) {
        int facing = BlockState.stairsFacing(state);
        boolean upside = BlockState.stairsUpside(state);
        int kind = STRAIGHT;
        int side = 0;

        long high = nb.state(FACING_TO_FACE[facing ^ 1]);
        if (isCornerPartner(high, facing, upside)) {
            int g = BlockState.stairsFacing(high);
            if (!sameFacingStair(nb.state(FACING_TO_FACE[g]), facing)) {
                kind = OUTER;
                side = g ^ 1;
            }
        }
        if (kind == STRAIGHT) {
            long low = nb.state(FACING_TO_FACE[facing]);
            if (isCornerPartner(low, facing, upside)) {
                int g = BlockState.stairsFacing(low);
                if (!sameFacingStair(nb.state(FACING_TO_FACE[g ^ 1]), facing)) {
                    kind = INNER;
                    side = g ^ 1;
                }
            }
        }
        return new int[]{kind, side};
    }

    private static boolean isCornerPartner(long nState, int facing, boolean upside) {
        if (BlockRegistry.byId(BlockState.typeId(nState)) != BlockRegistry.STAIR) return false;
        if (BlockState.stairsUpside(nState) != upside) return false;
        int g = BlockState.stairsFacing(nState);
        return (g >> 1) != (facing >> 1);
    }

    private static boolean sameFacingStair(long nState, int facing) {
        return BlockRegistry.byId(BlockState.typeId(nState)) == BlockRegistry.STAIR
                && BlockState.stairsFacing(nState) == facing;
    }

    @Override public long computePlacementState(PlacementContext ctx, long baseState) {
        final boolean upside = (ctx.ny == -1) || (ctx.ny == 0 && ctx.fy > 0.5f);
        return BlockState.asStairs(BlockState.make(getId()), ctx.playerFacing, upside);
    }
}
