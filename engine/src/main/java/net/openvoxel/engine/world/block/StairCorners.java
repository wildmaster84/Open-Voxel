package net.openvoxel.engine.world.block;

import net.openvoxel.engine.physics.PhysicsEngine.AABB;
import net.openvoxel.engine.rendering.FaceRenderer;
import net.openvoxel.engine.world.World;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongUnaryOperator;

public final class StairCorners {

    public static final int[] FACING_TO_FACE = {4, 5, 3, 2};
    private static final int[] FACE_DX = {0, 0, -1, 1, 0, 0};
    private static final int[] FACE_DZ = {0, 0, 0, 0, -1, 1};

    private static final Map<Integer, List<AABB>> BOX_CACHE = new ConcurrentHashMap<>();

    public static int[] resolve(World world, int x, int y, int z, long state) {
        return resolve(face -> world.getState(x + FACE_DX[(int) face], y, z + FACE_DZ[(int) face]), state);
    }

    public static int[] resolve(LongUnaryOperator neighborByFace, long state) {
        int facing = BlockState.stairsFacing(state);
        boolean upside = BlockState.stairsUpside(state);
        int kind = FaceRenderer.STAIR_STRAIGHT;
        int side = 0;

        long high = neighborByFace.applyAsLong(FACING_TO_FACE[facing ^ 1]);
        if (isCornerPartner(high, facing, upside)) {
            int g = BlockState.stairsFacing(high);

            if (!sameFacingStair(neighborByFace.applyAsLong(FACING_TO_FACE[g]), facing)) {
                kind = FaceRenderer.STAIR_OUTER;
                side = g ^ 1;
            }
        }
        if (kind == FaceRenderer.STAIR_STRAIGHT) {
            long low = neighborByFace.applyAsLong(FACING_TO_FACE[facing]);
            if (isCornerPartner(low, facing, upside)) {
                int g = BlockState.stairsFacing(low);
                if (!sameFacingStair(neighborByFace.applyAsLong(FACING_TO_FACE[g ^ 1]), facing)) {
                    kind = FaceRenderer.STAIR_INNER;
                    side = g ^ 1;
                }
            }
        }
        return new int[]{kind, side};
    }

    public static List<AABB> collisionBoxes(World world, int x, int y, int z, long state) {
        int[] ks = resolve(world, x, y, z, state);
        return boxes(BlockState.stairsFacing(state), BlockState.stairsUpside(state), ks[0], ks[1]);
    }

    private static List<AABB> boxes(int facing, boolean upside, int kind, int side) {
        int key = facing | (upside ? 4 : 0) | (kind << 3) | (side << 5);
        return BOX_CACHE.computeIfAbsent(key, k -> buildBoxes(facing, upside, kind, side));
    }

    private static List<AABB> buildBoxes(int facing, boolean upside, int kind, int side) {
        float y0a = upside ? 0.5f : 0f,  y1a = upside ? 1f : 0.5f;   // base slab
        float y0b = upside ? 0f : 0.5f, y1b = upside ? 0.5f : 1f;   // step boxes
        List<float[]> steps = FaceRenderer.stairStepBoxes(facing, kind, side);
        AABB[] boxes = new AABB[steps.size() + 1];
        boxes[0] = new AABB(0, y0a, 0, 1, y1a, 1);
        for (int i = 0; i < steps.size(); i++) {
            float[] b = steps.get(i);
            boxes[i + 1] = new AABB(b[0], y0b, b[1], b[2], y1b, b[3]);
        }
        return List.of(boxes);
    }

    private static boolean isCornerPartner(long nState, int facing, boolean upside) {
        BlockType nt = BlockType.fromId(BlockState.typeId(nState));
        if (nt.getShape() != BlockShape.STAIRS) return false;
        if (BlockState.stairsUpside(nState) != upside) return false;
        int g = BlockState.stairsFacing(nState);
        return (g >> 1) != (facing >> 1);
    }

    private static boolean sameFacingStair(long nState, int facing) {
        BlockType nt = BlockType.fromId(BlockState.typeId(nState));
        return nt.getShape() == BlockShape.STAIRS
            && BlockState.stairsFacing(nState) == facing;
    }

    private StairCorners() {}
}