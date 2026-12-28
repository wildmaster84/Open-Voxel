package net.openvoxel.engine.world.block;

import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.block.model.BlockModel;
import net.openvoxel.engine.world.block.model.BlockModelLoader;
import net.openvoxel.engine.world.block.BlockPlacement.PlacementContext;
import net.openvoxel.engine.world.block.BlockPlacement.BlockEditSink;

public enum BlockType {
    AIR    (0, BlockShape.CUBE) {
        @Override public boolean occludesLight()   { return false; }
    },
    BEDROCK(1, BlockShape.MODEL),
    DIRT   (2, BlockShape.MODEL),
    GRASS  (3, BlockShape.MODEL),
    STONE  (4, BlockShape.MODEL),
    SAND   (5, BlockShape.MODEL) {
        @Override public boolean isFallingBlock() { return true; }
    },
    WATER  (6, BlockShape.CUBE) {
        @Override public boolean isLiquid()        { return true; }
        @Override public RenderLayer renderLayer() { return RenderLayer.TRANSLUCENT; }
        @Override public int lightOpacity()       { return 2; }
    },
    SLAB   (7, BlockShape.SLAB) {
        @Override public boolean occludesLight()   { return false; }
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
            if (BlockState.typeId(existingState) != SLAB.getId()) return -1;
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
            return BlockState.asSlab(BlockState.make(SLAB.getId()), BlockState.SLAB_KIND_DOUBLE);
        }
    },
    STAIR  (8, BlockShape.STAIRS) {
        @Override public boolean occludesLight()   { return false; }
        @Override public long computePlacementState(PlacementContext ctx, long baseState) {
            final boolean upside = (ctx.ny == -1) || (ctx.ny == 0 && ctx.fy > 0.5f);
            return BlockState.asStairs(BlockState.make(getId()), ctx.playerFacing, upside);
        }
    },
    GLASS  (9, BlockShape.MODEL) {
        @Override public RenderLayer renderLayer() { return RenderLayer.TRANSLUCENT; }
        @Override public boolean occludesLight()   { return false; }
    },
    TORCH (10, BlockShape.MODEL) {
        @Override public boolean occludesLight()   { return false; }
        @Override public boolean isSolid()         { return false; }
        @Override public int lightEmission()      { return 14; }
    },
    FLOWER (11, BlockShape.MODEL) {
        @Override public boolean occludesLight()   { return false; }
        @Override public boolean isSolid()         { return false; }
        @Override public boolean isBurnable()      { return true; }
    },
    TALLGRASS (12, BlockShape.MODEL) {
        @Override public boolean occludesLight()   { return false; }
        @Override public boolean isSolid()         { return false; }
        @Override public boolean isBurnable()      { return true; }
    },
    PUMPKIN (13, BlockShape.MODEL) {
        @Override public boolean isDirectional() { return true; }
        @Override public boolean isBurnable()    { return true; }
    },
    OAK_LOG(14, BlockShape.CUBE) {
        @Override public boolean hasAxis() { return true; }
        @Override public boolean isBurnable() { return true; }
        @Override public Texture getTextureForFace(int face, long state) {
            int axis = BlockState.logAxis(state);
            boolean endGrain = (axis == BlockState.AXIS_Y && face <= 1)
                            || (axis == BlockState.AXIS_X && (face == 2 || face == 3))
                            || (axis == BlockState.AXIS_Z && (face == 4 || face == 5));
            return getTextureForFace(endGrain ? 0 : 2);
        }
    },
    OAK_LEAVES(15, BlockShape.MODEL) {
        @Override public boolean occludesLight()   { return false; }
        @Override public boolean isFoliage()       { return true; }
        @Override public int lightOpacity()       { return 1; }
        @Override public boolean isBurnable()      { return true; }
    },
    GRAVEL(16, BlockShape.MODEL) {
        @Override public boolean isFallingBlock() { return true; }
    },
    SNOW(17, BlockShape.MODEL),
    SNOWY_GRASS(18, BlockShape.MODEL),
    LAVA(19, BlockShape.CUBE) {
        @Override public boolean isLiquid()        { return true; }
        @Override public boolean occludesLight()   { return false; }
        @Override public RenderLayer renderLayer() { return RenderLayer.TRANSLUCENT; }
        @Override public int lightEmission()      { return 15; }
    },
    DOOR(20, BlockShape.MODEL) {
        @Override public boolean occludesLight()   { return false; }
        @Override boolean isDoor()                 { return true; }
        @Override public boolean isBurnable()      { return true; }
        @Override public boolean canPlaceAt(BlockEditSink world, int x, int y, int z) {
            return y + 1 < Chunk.HEIGHT
                    && BlockState.typeId(world.getStateAt(x, y, z)) == AIR.getId()
                    && BlockState.typeId(world.getStateAt(x, y + 1, z)) == AIR.getId();
        }
        @Override public long computePlacementState(PlacementContext ctx, long baseState) {
            return BlockState.asDoor(BlockState.make(getId()), ctx.playerFacing, false,
                    BlockPlacement.doorHingeRightFromClick(ctx.playerFacing, ctx.fx, ctx.fz));
        }
        @Override public boolean onUse(BlockEditSink world, int x, int y, int z, long state) {
            world.setBlock(x, y, z, BlockState.withDoorOpen(state, !BlockState.doorOpen(state)));
            return true;
        }
    },
    COAL_ORE    (22, BlockShape.MODEL),
    COPPER_ORE  (23, BlockShape.MODEL),
    IRON_ORE    (24, BlockShape.MODEL),
    GOLD_ORE    (25, BlockShape.MODEL),
    REDSTONE_ORE(26, BlockShape.MODEL),
    LAPIS_ORE   (27, BlockShape.MODEL),
    DIAMOND_ORE (28, BlockShape.MODEL),
    EMERALD_ORE (29, BlockShape.MODEL),
    FIRE        (30, BlockShape.MODEL) {
        @Override public boolean occludesLight()   { return false; }
        @Override public boolean occludes(long state) { return false; }
        @Override public boolean isSolid()         { return false; }
        @Override public int lightEmission()      { return 15; }
        @Override public boolean canPlaceAt(BlockEditSink world, int x, int y, int z) {
            if (isSolidAt(world, x, y - 1, z)) return true;
            if (isSolidAt(world, x, y + 1, z)) return true;
            return isSolidAt(world, x + 1, y, z) || isSolidAt(world, x - 1, y, z)
                    || isSolidAt(world, x, y, z + 1) || isSolidAt(world, x, y, z - 1);
        }
    };

    private static boolean isSolidAt(BlockEditSink world, int x, int y, int z) {
        return BlockType.fromId(BlockState.typeId(world.getStateAt(x, y, z))).isSolid();
    }

    private final int id;
    private final BlockModel model;
    private BlockModel[] modelVariants;
    private final BlockShape shape;

    BlockType(int id, BlockShape shape) {
        this.id = id;
        this.shape = shape;
        this.model = loadModel();

        if (model != null && isDoor()) {
            modelVariants = new BlockModel[16];
            for (int facing = 0; facing < 4; facing++) {
                for (int hinge = 0; hinge < 2; hinge++) {
                    for (int open = 0; open < 2; open++) {
                        modelVariants[facing * 4 + hinge * 2 + open] =
                                model.doorPanel(facing, open == 1, hinge == 1);
                    }
                }
            }
        } else if (model != null && isDirectional()) {
            modelVariants = new BlockModel[8];
            for (int s = 0; s < 4; s++) {
                for (int fl = 0; fl < 2; fl++) {
                    modelVariants[s * 2 + fl] = model.rotated(s, fl == 1);
                }
            }
        }
    }

    private BlockModel loadModel() {
        String path = "models/blocks/" + name().toLowerCase() + ".json";
        if (BlockType.class.getClassLoader().getResource(path) == null) return null;
        try {
            return BlockModelLoader.load(path);
        } catch (Exception e) {
            System.err.println("[BlockType] No model for " + name() + " (" + e.getMessage() + "), using cube");
            return null;
        }
    }

    public boolean occludesLight() { return true; }
    public int lightOpacity() { return occludesLight() ? 15 : 0; }
    public int lightEmission() { return 0; }
    public boolean isSolid()       { return this != AIR && !isLiquid(); }
    public boolean isLiquid()      { return false; }
    public boolean isFallingBlock() { return false; }
    public boolean isFoliage()     { return false; }

    public boolean isBurnable()    { return false; }

    public boolean spreadsFire()   { return isBurnable(); }

    public String soundGroup() {
        switch (this) {
            case GRASS: case TALLGRASS: case FLOWER: return "grass";
            case DIRT:                                 return "dirt";
            case SAND:                                 return "sand";
            case GRAVEL:                               return "gravel";
            case SNOW: case SNOWY_GRASS:               return "snow";
            case WATER:                                return "water";
            case LAVA:                                 return "lava";
            case GLASS:                               return "glass";
            case OAK_LOG: case OAK_LEAVES: case DOOR:
            case PUMPKIN:                              return "wood";
            default:                                   return "stone";
        }
    }

    public RenderLayer renderLayer() { return RenderLayer.OPAQUE; }

    public boolean occludes(long state) { return shape.occludes(state); }

    public BlockShape getShape() { return shape; }
    public BlockModel getModel() { return model; }

    public boolean isDirectional() { return false; }
    public boolean hasAxis()         { return false; }
    boolean isDoor()                 { return false; }

    public long computePlacementState(PlacementContext ctx, long baseState) {
        if (hasAxis()) {
            final int axis = (ctx.ny != 0) ? BlockState.AXIS_Y
                    : (ctx.nx != 0) ? BlockState.AXIS_X
                    : BlockState.AXIS_Z;
            return BlockState.withAxis(baseState, axis);
        }
        if (isDirectional()) {
            final boolean upside = (ctx.ny == -1) || (ctx.ny == 0 && ctx.fy > 0.5f);
            return BlockState.asDirectional(BlockState.make(getId()), ctx.playerFacing, upside);
        }
        return baseState;
    }

    public boolean canPlaceAt(BlockPlacement.BlockEditSink world, int x, int y, int z) {
        return true;
    }

    public void onPlaced(BlockPlacement.BlockEditSink world, int x, int y, int z, long placedState) {
    }

    public void onBroken(BlockPlacement.BlockEditSink world, int x, int y, int z, long brokenState) {
    }

    public boolean onUse(BlockPlacement.BlockEditSink world, int x, int y, int z, long state) {
        return false;
    }

    public long placeIntoExisting(BlockPlacement.BlockEditSink world, int x, int y, int z,
                                  long existingState, PlacementContext ctx) {
        return -1;
    }

    public BlockModel getModel(long state) {
        if (model == null) return null;
        if (isDoor()) {
            int i = (BlockState.doorFacing(state) & 3) * 4
                  + (BlockState.doorHinge(state) ? 2 : 0)
                  + (BlockState.doorOpen(state) ? 1 : 0);
            return modelVariants[i];
        }
        if (shape != BlockShape.MODEL) return null;
        if (!isDirectional()) return model;
        int f = BlockState.stairsFacing(state);
        int yaw = (f == BlockState.FACING_EAST)  ? 1 :
                  (f == BlockState.FACING_SOUTH) ? 2 :
                  (f == BlockState.FACING_WEST)  ? 3 : 0;
        boolean flip = BlockState.stairsUpside(state);
        return modelVariants[yaw * 2 + (flip ? 1 : 0)];
    }

    public Texture getTextureForFace(int face) {
        return model != null ? model.textureForFace(face) : null;
    }

    public Texture getTextureForFace(int face, long state) {
        return getTextureForFace(face);
    }

    public BlockType pickResult() { return this; }

    public boolean hiddenFromInventory() { return false; }

    public void forEachTexture(java.util.function.Consumer<Texture> fn) {
        if (model != null) {
            for (Texture tex : model.textures) {
                if (tex != null) fn.accept(tex);
            }
        }
    }

    public static void reloadTextures() {
        for (BlockType b : values()) {
            b.forEachTexture(Texture::reload);
        }
    }

    private static final BlockType[] ID_LOOKUP;
    static {
        BlockType[] vals = values();
        int maxId = 0;
        for (BlockType bt : vals) maxId = Math.max(maxId, bt.id);
        BlockType[] tmp = new BlockType[maxId + 1];
        for (BlockType bt : vals) tmp[bt.id] = bt;
        ID_LOOKUP = tmp;
    }

    public static BlockType fromId(int id) {
        if (id < 0 || id >= ID_LOOKUP.length) return AIR;
        BlockType bt = ID_LOOKUP[id];
        return bt != null ? bt : AIR;
    }

    public int getId() {
        return id;
    }

    public enum RenderLayer { OPAQUE, TRANSLUCENT }
}
