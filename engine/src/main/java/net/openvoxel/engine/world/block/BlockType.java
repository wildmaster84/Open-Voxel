package net.openvoxel.engine.world.block;

import net.openvoxel.engine.rendering.AnimatedTexture;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.world.block.model.BlockModel;
import net.openvoxel.engine.world.block.model.BlockModelLoader;
import net.openvoxel.engine.world.block.BlockPlacement.PlacementContext;
import net.openvoxel.engine.world.block.BlockPlacement.BlockEditSink;

public enum BlockType {
    AIR    (0, null, BlockShape.CUBE) {
        @Override public boolean occludesLight()   { return false; }
    },
    BEDROCK(1, texture("textures/blocks/bedrock.png"), BlockShape.MODEL),
    DIRT   (2, texture("textures/blocks/dirt.png"), BlockShape.MODEL),
    GRASS  (3, texture("textures/blocks/grass_block_top.png"), texture("textures/blocks/dirt.png"), texture("textures/blocks/grass_block_side.png"), BlockShape.MODEL),
    STONE  (4, texture("textures/blocks/stone.png"), BlockShape.MODEL),
    SAND   (5, texture("textures/blocks/sand.png"), BlockShape.MODEL) {
        @Override public boolean isFallingBlock() { return true; }
    },
    WATER  (6, texture("textures/blocks/water_still.png", true), BlockShape.CUBE) {
        @Override public boolean isLiquid()        { return true; }
        @Override public RenderLayer renderLayer() { return RenderLayer.TRANSLUCENT; }
        @Override public int lightOpacity()       { return 2; }
    },
    SLAB   (7, texture("textures/blocks/stone_slab_top.png"), texture("textures/blocks/stone_slab_top.png"), texture("textures/blocks/stone_slab_side.png"), BlockShape.SLAB) {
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
    STAIR  (8, texture("textures/blocks/stone.png"), BlockShape.STAIRS) {
        @Override public boolean occludesLight()   { return false; }
        @Override public long computePlacementState(PlacementContext ctx, long baseState) {
            final boolean upside = (ctx.ny == -1) || (ctx.ny == 0 && ctx.fy > 0.5f);
            return BlockState.asStairs(BlockState.make(getId()), ctx.playerFacing, upside);
        }
    },
    GLASS  (9, texture("textures/blocks/glass.png"), BlockShape.MODEL) {
        @Override public RenderLayer renderLayer() { return RenderLayer.TRANSLUCENT; }
        @Override public boolean occludesLight()   { return false; }
    },
    TORCH (10, texture("textures/blocks/torch.png"), BlockShape.MODEL) {
        @Override public boolean occludesLight()   { return false; }
        @Override public boolean isSolid()         { return false; }
        @Override public int lightEmission()      { return 14; }
    },
    FLOWER (11, texture("textures/blocks/poppy.png"), BlockShape.MODEL) {
        @Override public boolean occludesLight()   { return false; }
        @Override public boolean isSolid()         { return false; }
    },
    TALLGRASS (12, texture("textures/blocks/tall_grass_top.png"), BlockShape.MODEL) {
        @Override public boolean occludesLight()   { return false; }
        @Override public boolean isSolid()         { return false; }
    },
    PUMPKIN (13, texture("textures/blocks/pumpkin_top.png"), texture("textures/blocks/pumpkin_top.png"),
            texture("textures/blocks/pumpkin_side.png"), texture("textures/blocks/pumpkin_side.png"),
            texture("textures/blocks/carved_pumpkin.png"), texture("textures/blocks/pumpkin_side.png"),
            BlockShape.MODEL) {
        @Override public boolean isDirectional() { return true; }
        @Override public Texture getTextureForFace(int face, long state) {
            int f = BlockState.doorFacing(state);
            int carved = (f == BlockState.FACING_NORTH) ? 4
                       : (f == BlockState.FACING_SOUTH) ? 5
                       : (f == BlockState.FACING_EAST)  ? 3
                       :                                  2;
            if (face == carved) return front;
            if (face == 4) return left;
            return getTextureForFace(face);
        }
    },
    OAK_LOG(14, texture("textures/blocks/oak_log_top.png"), texture("textures/blocks/oak_log_top.png"), texture("textures/blocks/oak_log.png"), BlockShape.CUBE) {
        @Override public boolean hasAxis() { return true; }
        @Override public Texture getTextureForFace(int face, long state) {
            int axis = BlockState.logAxis(state);
            boolean endGrain = (axis == BlockState.AXIS_Y && face <= 1)
                            || (axis == BlockState.AXIS_X && (face == 2 || face == 3))
                            || (axis == BlockState.AXIS_Z && (face == 4 || face == 5));
            return endGrain ? top : left;
        }
    },
    OAK_LEAVES(15, texture("textures/blocks/oak_leaves.png"), BlockShape.MODEL) {
        @Override public boolean occludesLight()   { return false; }
        @Override public boolean isFoliage()       { return true; }
        @Override public int lightOpacity()       { return 1; }
    },
    GRAVEL(16, texture("textures/blocks/gravel.png"), BlockShape.MODEL) {
        @Override public boolean isFallingBlock() { return true; }
    },
    SNOW(17, texture("textures/blocks/snow.png"), BlockShape.MODEL),
    SNOWY_GRASS(18, texture("textures/blocks/snow.png"), texture("textures/blocks/dirt.png"), texture("textures/blocks/grass_block_snow.png"), BlockShape.MODEL),
    LAVA(19, texture("textures/blocks/lava_still.png", 0.1f, true), BlockShape.CUBE) {
        @Override public boolean isLiquid()        { return true; }
        @Override public boolean occludesLight()   { return false; }
        @Override public RenderLayer renderLayer() { return RenderLayer.TRANSLUCENT; }
        @Override public int lightEmission()      { return 15; }
    },
    DOOR(20, texture("textures/blocks/oak_door_bottom.png"), BlockShape.DOOR) {
        @Override public boolean occludesLight()   { return false; }
        @Override public boolean canPlaceAt(BlockEditSink world, int x, int y, int z) {
            return BlockState.typeId(world.getStateAt(x, y, z)) == AIR.getId()
                    && BlockState.typeId(world.getStateAt(x, y + 1, z)) == AIR.getId();
        }
        @Override public long computePlacementState(PlacementContext ctx, long baseState) {
            return BlockState.asDoor(BlockState.make(getId()), ctx.playerFacing, false, false,
                    BlockPlacement.doorHingeRightFromClick(ctx.playerFacing, ctx.fx, ctx.fz));
        }
        @Override public void onPlaced(BlockEditSink world, int x, int y, int z, long placedState) {
            world.setBlock(x, y + 1, z, BlockState.asDoor(
                    BlockState.make(DOOR_UPPER.getId()),
                    BlockState.doorFacing(placedState), false, true,
                    BlockState.doorHinge(placedState)));
        }
        @Override public void onBroken(BlockEditSink world, int x, int y, int z, long brokenState) {
            if (BlockState.typeId(world.getStateAt(x, y + 1, z)) == DOOR_UPPER.getId()) {
                world.setBlock(x, y + 1, z, BlockState.make(AIR.getId()));
            }
        }
        @Override public boolean onUse(BlockEditSink world, int x, int y, int z, long state) {
            toggleDoor(world, x, y, z, state);
            return true;
        }
    },
    DOOR_UPPER(21, texture("textures/blocks/oak_door_top.png"), BlockShape.DOOR) {
        @Override public boolean occludesLight()   { return false; }
        @Override public boolean hiddenFromInventory() { return true; }
        @Override public BlockType pickResult()    { return DOOR; }
        @Override public void onBroken(BlockEditSink world, int x, int y, int z, long brokenState) {
            if (y - 1 >= 1
                    && BlockState.typeId(world.getStateAt(x, y - 1, z)) == DOOR.getId()) {
                world.setBlock(x, y - 1, z, BlockState.make(AIR.getId()));
            }
        }
        @Override public boolean onUse(BlockEditSink world, int x, int y, int z, long state) {
            toggleDoor(world, x, y, z, state);
            return true;
        }
    },
    COAL_ORE    (22, texture("textures/blocks/coal_ore.png"), BlockShape.MODEL),
    COPPER_ORE  (23, texture("textures/blocks/copper_ore.png"), BlockShape.MODEL),
    IRON_ORE    (24, texture("textures/blocks/iron_ore.png"), BlockShape.MODEL),
    GOLD_ORE    (25, texture("textures/blocks/gold_ore.png"), BlockShape.MODEL),
    REDSTONE_ORE(26, texture("textures/blocks/redstone_ore.png"), BlockShape.MODEL),
    LAPIS_ORE   (27, texture("textures/blocks/lapis_ore.png"), BlockShape.MODEL),
    DIAMOND_ORE (28, texture("textures/blocks/diamond_ore.png"), BlockShape.MODEL),
    EMERALD_ORE (29, texture("textures/blocks/emerald_ore.png"), BlockShape.MODEL);

    private static void toggleDoor(BlockEditSink world, int x, int y, int z, long state) {
        final boolean open = !BlockState.doorOpen(state);
        final int lowerY = (BlockState.typeId(state) == DOOR_UPPER.getId()) ? y - 1 : y;
        for (int i = 0; i < 2; i++) {
            final int yy = lowerY + i;
            final long cur = world.getStateAt(x, yy, z);
            final BlockType ct = BlockType.fromId(BlockState.typeId(cur));
            if (ct != DOOR && ct != DOOR_UPPER) continue;
            world.setBlock(x, yy, z, BlockState.withDoorOpen(cur, open));
        }
    }

    private final int id;
    private final BlockModel model;
    private BlockModel[] modelVariants;

    public final Texture top, bottom, left, right, front, back;
    private final BlockShape shape;

    BlockType(int id, Texture allFaces, BlockShape shape) {
        this(id, allFaces, allFaces, allFaces, shape);
    }

    BlockType(int id, Texture top, Texture bottom, Texture sides, BlockShape shape) {
        this(id, top, bottom, sides, sides, sides, sides, shape);
    }

    BlockType(int id, Texture top, Texture bottom, Texture left, Texture right, Texture front, Texture back,
              BlockShape shape) {
        this.id = id;
        this.top = top; this.bottom = bottom;
        this.left = left; this.right = right;
        this.front = front; this.back = back;
        this.shape = shape;
        this.model = (shape == BlockShape.MODEL) ? loadModel() : null;

        if (model != null && isDirectional()) {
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
            case OAK_LOG: case OAK_LEAVES: case DOOR: case DOOR_UPPER:
            case PUMPKIN:                              return "wood";
            default:                                   return "stone";
        }
    }

    public RenderLayer renderLayer() { return RenderLayer.OPAQUE; }

    public BlockShape getShape() { return shape; }
    public BlockModel getModel() { return model; }

    public boolean isDirectional() { return false; }
    public boolean hasAxis()         { return false; }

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
        if (model == null || !isDirectional()) return model;
        int f = BlockState.stairsFacing(state);
        int yaw = (f == BlockState.FACING_EAST)  ? 1 :
                  (f == BlockState.FACING_SOUTH) ? 2 :
                  (f == BlockState.FACING_WEST)  ? 3 : 0;
        boolean flip = BlockState.stairsUpside(state);
        return modelVariants[yaw * 2 + (flip ? 1 : 0)];
    }

    public Texture getTextureForFace(int face) {
        switch (face) {
            case 0: return top;
            case 1: return bottom;
            case 2: return left;
            case 3: return right;
            case 4: return front;
            case 5: return back;
            default: return null;
        }
    }

    public Texture getTextureForFace(int face, long state) {
        return getTextureForFace(face);
    }

    public BlockType pickResult() { return this; }

    public boolean hiddenFromInventory() { return false; }

    public void forEachTexture(java.util.function.Consumer<Texture> fn) {
        if (back != null) fn.accept(back);
        if (bottom != null) fn.accept(bottom);
        if (front != null) fn.accept(front);
        if (left != null) fn.accept(left);
        if (right != null) fn.accept(right);
        if (top != null) fn.accept(top);
        net.openvoxel.engine.world.block.model.BlockModel m = getModel();
        if (m != null) {
            for (Texture tex : m.textures) {
                if (tex != null) fn.accept(tex);
            }
        }
    }

    private static Texture texture(String path) {
        Texture t = new Texture(path);
        t.initArrayLayers(1);
        return t;
    }

    public static void reloadTextures() {
        for (BlockType b : values()) {
            b.forEachTexture(Texture::reload);
        }
    }

    private static Texture texture(String path, boolean animated) {
        if (animated) {
            AnimatedTexture t = new AnimatedTexture(path, 0.2f);
            t.initArrayLayers(t.frameCount());
            return t;
        }
        Texture t = new Texture(path);
        t.initArrayLayers(1);
        return t;
    }

    private static Texture texture(String path, float frameSeconds, Boolean pingPong) {
        AnimatedTexture t = new AnimatedTexture(path, frameSeconds, pingPong);
        t.initArrayLayers(t.frameCount());
        return t;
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
