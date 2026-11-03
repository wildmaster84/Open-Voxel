package net.openvoxel.engine.world.block;

import net.openvoxel.engine.physics.PhysicsEngine.AABB;
import net.openvoxel.engine.rendering.FaceRenderer;
import net.openvoxel.engine.world.block.model.BlockModel;
import net.openvoxel.engine.world.block.model.BlockModelLoader;
import net.openvoxel.engine.world.AbstractBlock.Facing;

import java.util.List;

/**
 * Geometry + collision shape of a block. All block behavior that depends on
 * the physical shape lives here, so adding a new block only means picking a
 * shape (or adding one here) instead of special-casing renderers/physics.
 */
public enum BlockShape {
    CUBE {
        @Override public float[][] quads(long state) { return CUBE_QUADS; }
        @Override public int[] faceIndices(long state) { return CUBE_FACES; }
        @Override public List<AABB> collisionBoxes(long state) { return FULL_CUBE; }
        @Override public boolean occludes(long state) { return true; }
    },
    SLAB {
        @Override public float[][] quads(long state) {
            int kind = BlockState.slabKind(state);
            if (kind == BlockState.SLAB_KIND_DOUBLE) return CUBE_QUADS;
            if (kind >= BlockState.SLAB_KIND_VERTICAL_NORTH) {
                return VERTICAL_SLAB_QUADS[kind - BlockState.SLAB_KIND_VERTICAL_NORTH];
            }
            return (kind == BlockState.SLAB_KIND_TOP) ? SLAB_TOP_QUADS : SLAB_BOTTOM_QUADS;
        }
        @Override public int[] faceIndices(long state) {
            int kind = BlockState.slabKind(state);
            if (kind == BlockState.SLAB_KIND_DOUBLE) return CUBE_FACES;
            if (kind >= BlockState.SLAB_KIND_VERTICAL_NORTH) {
                return VERTICAL_SLAB_FACES[kind - BlockState.SLAB_KIND_VERTICAL_NORTH];
            }
            return (kind == BlockState.SLAB_KIND_TOP) ? SLAB_TOP_FACES : SLAB_BOTTOM_FACES;
        }
        @Override public List<AABB> collisionBoxes(long state) {
            int kind = BlockState.slabKind(state);
            if (kind == BlockState.SLAB_KIND_DOUBLE) return FULL_CUBE;
            if (kind >= BlockState.SLAB_KIND_VERTICAL_NORTH) {
                return VERTICAL_SLAB_BOXES[kind - BlockState.SLAB_KIND_VERTICAL_NORTH];
            }
            return (kind == BlockState.SLAB_KIND_TOP) ? TOP_HALF : BOTTOM_HALF;
        }
        @Override public boolean occludes(long state) {
            return BlockState.slabKind(state) == BlockState.SLAB_KIND_DOUBLE;
        }
    },
    STAIRS {
        @Override public float[][] quads(long state) {
            return stairQuads(BlockState.stairsFacing(state), BlockState.stairsUpside(state));
        }
        @Override public int[] faceIndices(long state) {
            return stairFaces(BlockState.stairsFacing(state), BlockState.stairsUpside(state));
        }
        @Override public List<AABB> collisionBoxes(long state) {
            return stairBoxes(BlockState.stairsFacing(state), BlockState.stairsUpside(state));
        }
        @Override public boolean occludes(long state) { return false; }
    },
    /** Custom geometry from a BlockBench JSON model. */
    MODEL {
        @Override public float[][] quads(long state) {
            BlockModel m = BlockType.fromId(BlockState.typeId(state)).getModel(state);
            return (m != null) ? m.quads : EMPTY_QUADS;
        }
        @Override public List<AABB> collisionBoxes(long state) {
            BlockModel m = BlockType.fromId(BlockState.typeId(state)).getModel(state);
            return (m != null) ? m.collisionBoxes : FULL_CUBE;
        }
        @Override public boolean occludes(long state) {
            BlockModel m = BlockType.fromId(BlockState.typeId(state)).getModel(state);
            return m != null && m.fullCube;
        }
    },
    /** Two-block door: thin panel on the facing edge (closed) or hinged edge
     *  (open). Lower/upper halves share geometry; only textures differ. */
    DOOR {
        @Override public float[][] quads(long state) {
            int i = doorVariantIndex(state);
            return DOOR_QUADS[i];
        }
        @Override public int[] faceIndices(long state) {
            return DOOR_FACES[doorVariantIndex(state)];
        }
        @Override public List<AABB> collisionBoxes(long state) {
            int i = (BlockState.doorFacing(state) & 3) * 4
                  + (BlockState.doorHinge(state) ? 2 : 0)
                  + (BlockState.doorOpen(state) ? 1 : 0);
            return DOOR_BOXES[i];
        }
        @Override public boolean occludes(long state) { return false; }
    };

    /** Baked quads: each quad is 6 vertices x 5 floats (x,y,z,u,v). */
    public abstract float[][] quads(long state);
    /** Face index per quad, parallel to {@link #quads(long)}: the boundary
     *  face each quad lies on, or -1 for interior quads. Precomputed once at
     *  class init with the same geometric rule the mesher uses, so meshing
     *  skips the per-quad 6-vert scan. Null (default) for dynamic shapes
     *  (MODEL) — callers fall back to geometric classification. */
    public int[] faceIndices(long state) { return null; }
    /** Local [0..1] collision boxes. */
    public abstract List<AABB> collisionBoxes(long state);
    /** Whether this state hides the neighboring block's face against it. */
    public abstract boolean occludes(long state);

    private static final List<AABB> FULL_CUBE  = List.of(new AABB(0, 0, 0, 1, 1, 1));
    private static final float[][] EMPTY_QUADS = new float[0][];

    private static final List<AABB> BOTTOM_HALF = List.of(new AABB(0, 0, 0, 1, 0.5f, 1));
    private static final List<AABB> TOP_HALF    = List.of(new AABB(0, 0.5f, 0, 1, 1, 1));

    private static final float[][] CUBE_QUADS = {
        FaceRenderer.FaceVertices.get(0), FaceRenderer.FaceVertices.get(1),
        FaceRenderer.FaceVertices.get(2), FaceRenderer.FaceVertices.get(3),
        FaceRenderer.FaceVertices.get(4), FaceRenderer.FaceVertices.get(5)
    };
    private static final int[] CUBE_FACES = facesFor(CUBE_QUADS);

    private static final float[][] SLAB_BOTTOM_QUADS = toArrays(FaceRenderer.slabQuads(false));
    private static final float[][] SLAB_TOP_QUADS    = toArrays(FaceRenderer.slabQuads(true));
    private static final int[] SLAB_BOTTOM_FACES = facesFor(SLAB_BOTTOM_QUADS);
    private static final int[] SLAB_TOP_FACES    = facesFor(SLAB_TOP_QUADS);

    // 4 facings x 2 up/down variants, precomputed.
    private static final float[][][] STAIR_QUADS = new float[8][][];
    private static final int[][] STAIR_FACES = new int[8][];
    private static final List<AABB>[] STAIR_BOXES = buildStairBoxes();

    static {
        for (int facing = 0; facing < 4; facing++) {
            STAIR_QUADS[facing * 2 + 0] = toArrays(FaceRenderer.stairQuads(quadFacing(facing), false));
            STAIR_QUADS[facing * 2 + 1] = toArrays(FaceRenderer.stairQuads(quadFacing(facing), true));
            STAIR_FACES[facing * 2 + 0] = facesFor(STAIR_QUADS[facing * 2 + 0]);
            STAIR_FACES[facing * 2 + 1] = facesFor(STAIR_QUADS[facing * 2 + 1]);
        }
    }

    private static float[][] stairQuads(int facing, boolean upsideDown) {
        return STAIR_QUADS[(facing & 3) * 2 + (upsideDown ? 1 : 0)];
    }

    private static int[] stairFaces(int facing, boolean upsideDown) {
        return STAIR_FACES[(facing & 3) * 2 + (upsideDown ? 1 : 0)];
    }

    private static List<AABB> stairBoxes(int facing, boolean upsideDown) {
        return STAIR_BOXES[(facing & 3) * 2 + (upsideDown ? 1 : 0)];
    }

    /** Same facing->visual mapping the renderer previously used. */
    private static Facing quadFacing(int f) {
        // State facing points where the block FACES; the visual model front
        // points the opposite way. Single mapping, documented on Facing.
        switch (f & 3) {
            case 2: return Facing.WEST;   // FACING_EAST
            case 3: return Facing.EAST;   // FACING_WEST
            case 1: return Facing.NORTH;  // FACING_SOUTH
            default: return Facing.SOUTH; // FACING_NORTH
        }
    }

    @SuppressWarnings("unchecked")
    private static List<AABB>[] buildStairBoxes() {
        List<AABB>[] boxes = new List[8];
        for (int facing = 0; facing < 4; facing++) {
            for (int upside = 0; upside < 2; upside++) {
                boolean up = upside == 1;
                float y0a = up ? 0.5f : 0.0f, y1a = up ? 1.0f : 0.5f;
                float y0b = up ? 0.0f : 0.5f, y1b = up ? 0.5f : 1.0f;

                float x0 = 0f, x1 = 1f, z0 = 0f, z1 = 1f;
                switch (facing) {
                    case 3:  x0 = 0.5f; x1 = 1f;   break;
                    case 2:  x0 = 0.0f; x1 = 0.5f; break;
                    case 0:  z0 = 0.5f; z1 = 1f;   break;
                    case 1:  z0 = 0.0f; z1 = 0.5f; break;
                }

                boxes[facing * 2 + upside] = List.of(
                    new AABB(0f, y0a, 0f, 1f, y1a, 1f),
                    new AABB(x0, y0b, z0, x1, y1b, z1)
                );
            }
        }
        return boxes;
    }

    private static float[][] toArrays(List<float[]> quads) {
        float[][] out = new float[quads.size()][];
        for (int i = 0; i < quads.size(); i++) out[i] = quads.get(i);
        return out;
    }

    /** Face index per quad of a baked table (geometric classification),
     *  parallel to the quad array — computed once at class init. */
    private static int[] facesFor(float[][] quads) {
        int[] out = new int[quads.length];
        for (int i = 0; i < quads.length; i++) out[i] = FaceRenderer.faceOfQuad(quads[i]);
        return out;
    }

    // ---- door variants: 4 facings x 2 open x 2 half x 2 hinge, precomputed ----
    private static int doorVariantIndex(long state) {
        return (BlockState.doorFacing(state) & 3) * 8
             + (BlockState.doorHinge(state) ? 4 : 0)
             + (BlockState.doorOpen(state) ? 2 : 0)
             + (BlockState.doorUpper(state) ? 1 : 0);
    }

    private static final float[][][] DOOR_QUADS = new float[32][][];
    private static final int[][] DOOR_FACES = new int[32][];
    private static final List<AABB>[] DOOR_BOXES = buildDoorBoxes();

    private static final float[][][] VERTICAL_SLAB_QUADS = new float[4][][];
    private static final int[][] VERTICAL_SLAB_FACES = new int[4][];
    private static final List<AABB>[] VERTICAL_SLAB_BOXES = buildVerticalSlabBoxes();
    static {
        for (int facing = 0; facing < 4; facing++) {
            VERTICAL_SLAB_QUADS[facing] = toArrays(FaceRenderer.verticalSlabQuads(facing));
            VERTICAL_SLAB_FACES[facing] = facesFor(VERTICAL_SLAB_QUADS[facing]);
        }
    }
    @SuppressWarnings("unchecked")
    private static List<AABB>[] buildVerticalSlabBoxes() {
        List<AABB>[] boxes = new List[4];
        boxes[0] = List.of(new AABB(0, 0, 0, 1, 1, 0.5f)); // NORTH: front half
        boxes[1] = List.of(new AABB(0, 0, 0.5f, 1, 1, 1)); // SOUTH: back half
        boxes[2] = List.of(new AABB(0.5f, 0, 0, 1, 1, 1)); // EAST: right half
        boxes[3] = List.of(new AABB(0, 0, 0, 0.5f, 1, 1)); // WEST: left half
        return boxes;
    }

    static {
        for (int facing = 0; facing < 4; facing++) {
            for (int hinge = 0; hinge < 2; hinge++) {
                for (int open = 0; open < 2; open++) {
                    for (int upper = 0; upper < 2; upper++) {
                        int i = facing * 8 + hinge * 4 + open * 2 + upper;
                        DOOR_QUADS[i] = toArrays(
                            FaceRenderer.doorQuads(facing, open == 1, upper == 1, hinge == 1));
                        DOOR_FACES[i] = facesFor(DOOR_QUADS[i]);
                    }
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static List<AABB>[] buildDoorBoxes() {
        List<AABB>[] boxes = new List[16];
        for (int facing = 0; facing < 4; facing++) {
            for (int hinge = 0; hinge < 2; hinge++) {
                for (int open = 0; open < 2; open++) {
                    boxes[facing * 4 + hinge * 2 + open] = List.of(
                        FaceRenderer.doorCollisionBox(facing, open == 1, hinge == 1));
                }
            }
        }
        return boxes;
    }
}
