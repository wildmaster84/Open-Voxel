package net.openvoxel.engine.world.block;

import net.openvoxel.engine.rendering.AnimatedTexture;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.world.block.model.BlockModel;
import net.openvoxel.engine.world.block.model.BlockModelLoader;
import net.openvoxel.engine.world.block.BlockPlacement.PlacementContext;
import net.openvoxel.engine.world.block.BlockPlacement.BlockEditSink;

/**
 * Property-driven block registry. Adding a new block is ONE enum constant:
 *   MY_BLOCK(nextId, texture("textures/blocks/my_block.png"), BlockShape.CUBE)
 * — rendering, lighting, physics, meshing and picking all derive from the
 * properties below.
 */
public enum BlockType {
    AIR    (0, null, BlockShape.CUBE) {
        @Override public boolean occludesLight()   { return false; }
    },
    BEDROCK(1, texture("textures/blocks/bedrock.png"), BlockShape.CUBE),
    DIRT   (2, texture("textures/blocks/dirt.png"), BlockShape.CUBE),
    GRASS  (3, texture("textures/blocks/grass_block_top.png"), texture("textures/blocks/dirt.png"), texture("textures/blocks/grass_block_side.png"), BlockShape.CUBE),
    STONE  (4, texture("textures/blocks/stone.png"), BlockShape.CUBE),
    SAND   (5, texture("textures/blocks/sand.png"), BlockShape.CUBE) {
        @Override public boolean isFallingBlock() { return true; }
    },
    WATER  (6, texture("textures/blocks/water_still.png", true), BlockShape.CUBE) {
        @Override public boolean isLiquid()        { return true; }
        @Override public RenderLayer renderLayer() { return RenderLayer.TRANSLUCENT; }
        @Override public int lightOpacity()       { return 2; }
    },
    SLAB   (7, texture("textures/blocks/stone_slab_top.png"), texture("textures/blocks/stone_slab_top.png"), texture("textures/blocks/stone_slab_side.png"), BlockShape.SLAB) {
        @Override public boolean occludesLight()   { return false; }
        /** The slab always HUGS the clicked face: top face -> bottom slab,
         *  bottom face -> top slab, side face -> the vertical slab flush
         *  against that face (parallel to it). */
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
        /** Slab into a slab cell: merge into a double when the click lands
         *  in the existing slab's EMPTY half (MC double-slab rule). The
         *  axis per kind: horizontals use fy, verticals use fx/fz. Clicking
         *  the face bordering the empty half counts as inside it. */
        @Override public long placeIntoExisting(BlockEditSink world, int x, int y, int z,
                                                long existingState, PlacementContext ctx) {
            if (BlockState.typeId(existingState) != SLAB.getId()) return -1;
            final int kind = BlockState.slabKind(existingState);
            final int axis;            // 0=X, 1=Y, 2=Z
            final boolean emptyHigh;
            switch (kind) {
                case BlockState.SLAB_KIND_BOTTOM:        axis = 1; emptyHigh = true;  break;
                case BlockState.SLAB_KIND_TOP:           axis = 1; emptyHigh = false; break;
                case BlockState.SLAB_KIND_VERTICAL_WEST: axis = 0; emptyHigh = true;  break;
                case BlockState.SLAB_KIND_VERTICAL_EAST: axis = 0; emptyHigh = false; break;
                case BlockState.SLAB_KIND_VERTICAL_NORTH: axis = 2; emptyHigh = true;  break;
                case BlockState.SLAB_KIND_VERTICAL_SOUTH: axis = 2; emptyHigh = false; break;
                default: return -1; // already double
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
        /** Upside-down when clicking the underside of a block, or the
         *  upper half of a side face. */
        @Override public long computePlacementState(PlacementContext ctx, long baseState) {
            final boolean upside = (ctx.ny == -1) || (ctx.ny == 0 && ctx.fy > 0.5f);
            return BlockState.asStairs(BlockState.make(getId()), ctx.playerFacing, upside);
        }
    },
    GLASS  (9, texture("textures/blocks/glass.png"), BlockShape.CUBE) {
        @Override public RenderLayer renderLayer() { return RenderLayer.TRANSLUCENT; }
        @Override public boolean occludesLight()   { return false; }
    },
    // ---- model-backed custom blocks (BlockBench JSON) ----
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
    // Cube with a state-aware carved face: front field holds carved_pumpkin,
    // left/right/back hold pumpkin_side. getTextureForFace(face, state) puts
    // the carved texture on the facing side only (see override below).
    PUMPKIN (13, texture("textures/blocks/pumpkin_top.png"), texture("textures/blocks/pumpkin_top.png"),
            texture("textures/blocks/pumpkin_side.png"), texture("textures/blocks/pumpkin_side.png"),
            texture("textures/blocks/carved_pumpkin.png"), texture("textures/blocks/pumpkin_side.png"),
            BlockShape.CUBE) {
        @Override public boolean isDirectional() { return true; }
        @Override public Texture getTextureForFace(int face, long state) {
            int f = BlockState.doorFacing(state); // same bits as stairsFacing
            int carved = (f == BlockState.FACING_NORTH) ? 4   // -Z
                       : (f == BlockState.FACING_SOUTH) ? 5   // +Z
                       : (f == BlockState.FACING_EAST)  ? 3   // +X
                       :                                  2;  // -X
            if (face == carved) return front;      // front field = carved
            if (face == 4) return left;            // non-carved -Z side shows side texture
            return getTextureForFace(face);
        }
    },
    // ---- natural blocks (terrain gen) ----
    OAK_LOG(14, texture("textures/blocks/oak_log_top.png"), texture("textures/blocks/oak_log_top.png"), texture("textures/blocks/oak_log.png"), BlockShape.CUBE) {
        // Axis block (MC log rule): the log runs along the axis of the face
        // it was placed against. End-grain on the two axis faces, bark else.
        // (isDirectional() is yaw-only — it can't express lying on a side.)
        @Override public boolean hasAxis() { return true; }
        @Override public Texture getTextureForFace(int face, long state) {
            int axis = BlockState.logAxis(state);
            boolean endGrain = (axis == BlockState.AXIS_Y && face <= 1)
                            || (axis == BlockState.AXIS_X && (face == 2 || face == 3))
                            || (axis == BlockState.AXIS_Z && (face == 4 || face == 5));
            return endGrain ? top : left;
        }
    },
    OAK_LEAVES(15, texture("textures/blocks/oak_leaves.png"), BlockShape.CUBE) {
        @Override public boolean occludesLight()   { return false; }
        @Override public boolean isFoliage()       { return true; }
        @Override public int lightOpacity()       { return 1; } // filters skylight per layer
    },
    GRAVEL(16, texture("textures/blocks/gravel.png"), BlockShape.CUBE) {
        @Override public boolean isFallingBlock() { return true; }
    },
    SNOW(17, texture("textures/blocks/snow.png"), BlockShape.CUBE),
    SNOWY_GRASS(18, texture("textures/blocks/snow.png"), texture("textures/blocks/dirt.png"), texture("textures/blocks/grass_block_snow.png"), BlockShape.CUBE),
    LAVA(19, texture("textures/blocks/lava_still.png", 0.1f, true), BlockShape.CUBE) {
        @Override public boolean isLiquid()        { return true; }
        @Override public boolean occludesLight()   { return false; } // glows, doesn't block
        @Override public RenderLayer renderLayer() { return RenderLayer.TRANSLUCENT; } // same pass as water: inside-view renders, no x-ray
        @Override public int lightEmission()      { return 15; }
    },
    // ---- doors: two-block structure, DOOR = lower half (the item),
    //      DOOR_UPPER = upper half (never held, maps pick back to DOOR) ----
    DOOR(20, texture("textures/blocks/oak_door_bottom.png"), BlockShape.DOOR) {
        @Override public boolean occludesLight()   { return false; }
        /** Doors occupy two cells; both must be free before placing
         *  either half. */
        @Override public boolean canPlaceAt(BlockEditSink world, int x, int y, int z) {
            return BlockState.typeId(world.getStateAt(x, y, z)) == AIR.getId()
                    && BlockState.typeId(world.getStateAt(x, y + 1, z)) == AIR.getId();
        }
        /** Facing from player yaw, closed, lower half; hinge from which
         *  side of the cell was clicked (MC rule). The upper half is
         *  placed by onPlaced once this cell is accepted. */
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
        /** Right-clicked a door (either half): flip the open bit on both
         *  halves. Consumes the click. */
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
            if (y - 1 >= 1 // y=0 is the unbreakable bedrock floor
                    && BlockState.typeId(world.getStateAt(x, y - 1, z)) == DOOR.getId()) {
                world.setBlock(x, y - 1, z, BlockState.make(AIR.getId()));
            }
        }
        @Override public boolean onUse(BlockEditSink world, int x, int y, int z, long state) {
            toggleDoor(world, x, y, z, state);
            return true;
        }
    },

    // ---- ores: generated as veins in the stone body (see
    //      TerrainGenerator.placeOres) ------------------------------------
    COAL_ORE    (22, texture("textures/blocks/coal_ore.png"), BlockShape.CUBE),
    COPPER_ORE  (23, texture("textures/blocks/copper_ore.png"), BlockShape.CUBE),
    IRON_ORE    (24, texture("textures/blocks/iron_ore.png"), BlockShape.CUBE),
    GOLD_ORE    (25, texture("textures/blocks/gold_ore.png"), BlockShape.CUBE),
    REDSTONE_ORE(26, texture("textures/blocks/redstone_ore.png"), BlockShape.CUBE),
    LAPIS_ORE   (27, texture("textures/blocks/lapis_ore.png"), BlockShape.CUBE),
    DIAMOND_ORE (28, texture("textures/blocks/diamond_ore.png"), BlockShape.CUBE),
    EMERALD_ORE (29, texture("textures/blocks/emerald_ore.png"), BlockShape.CUBE);

    /** Shared door toggle: flip the open bit on both halves of the door
     *  that owns the clicked cell. */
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
    private final BlockModel model; // non-null only for MODEL shapes
    private BlockModel[] modelVariants; // lazy: 4 yaw x 2 flip, directional blocks only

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
        // Directional variants built eagerly: the mesher pool reads them
        // concurrently, so lazy init would be an unsafe publication.
        if (model != null && isDirectional()) {
            modelVariants = new BlockModel[8];
            for (int s = 0; s < 4; s++) {
                for (int fl = 0; fl < 2; fl++) {
                    modelVariants[s * 2 + fl] = model.rotated(s, fl == 1);
                }
            }
        }
    }

    /** Optional model path override for MODEL shapes (set via constructor arg). */
    private BlockModel loadModel() {
        String path = "models/blocks/" + name().toLowerCase() + ".json";
        try {
            return BlockModelLoader.load(path);
        } catch (Exception e) {
            System.err.println("[BlockType] No model for " + name() + " (" + e.getMessage() + "), using cube");
            return null;
        }
    }

    // ---- properties (override in enum constants when needed) ----

    /** Blocks skylight propagation. */
    public boolean occludesLight() { return true; }
    /** How much skylight is lost passing through this block (0 = transparent). */
    public int lightOpacity() { return occludesLight() ? 15 : 0; }
    /** Light this block emits (0 = none). */
    public int lightEmission() { return 0; }
    /** Player collides with it. */
    public boolean isSolid()       { return this != AIR && !isLiquid(); }
    /** Water-like: swimming physics, no collision, lowered top surface. */
    public boolean isLiquid()      { return false; }

    /** Falls through non-solid cells when unsupported (sand, gravel).
     *  Driven by FallingBlockSimulator on the world-owning server. */
    public boolean isFallingBlock() { return false; }
    /** Foliage (leaves): never culls neighbors' faces; leaf-vs-leaf faces
     *  always draw (MC "fancy" leaves). Solid, but see-through geometry. */
    public boolean isFoliage()     { return false; }

    /**
     * Sound material for break/place/step effects — the engine plays
     * {@code block.<group>.break|place|step} from sounds/index.json, so a
     * new material is one entry here plus one sound def (pure data).
     * Groups with no defs simply stay silent.
     */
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

    /** Which render pass draws it. */
    public RenderLayer renderLayer() { return RenderLayer.OPAQUE; }

    public BlockShape getShape() { return shape; }
    public BlockModel getModel() { return model; }

    /**
     * True when placement should encode a facing (+optional upside-down)
     * in the block state and the model should rotate to match.
     */
    public boolean isDirectional() { return false; }
    /** Axis-rotatable cube (logs): placement picks X/Y/Z from the clicked
     *  face; textures rotate via getTextureForFace(face, state). */
    public boolean hasAxis()         { return false; }

    // ---- placement + interaction hooks (override per block type) ----

    /**
     * Computes the packed state for a fresh placement from the click.
     * Default: no properties — the plain block state. Override for
     * stateful blocks (slabs, stairs, doors, directional, axis).
     */
    public long computePlacementState(PlacementContext ctx, long baseState) {
        if (hasAxis()) {
            // Axis blocks (logs): the log runs along the axis of the clicked
            // face — click the top/bottom of a block for an upright log, a
            // side face for a sideways one (MC rule).
            final int axis = (ctx.ny != 0) ? BlockState.AXIS_Y
                    : (ctx.nx != 0) ? BlockState.AXIS_X
                    : BlockState.AXIS_Z;
            return BlockState.withAxis(baseState, axis);
        }
        if (isDirectional()) {
            // Directional blocks (pumpkin, directional models): facing from
            // player yaw; upside-down when clicking the underside of a block
            // or the upper half of a side face.
            final boolean upside = (ctx.ny == -1) || (ctx.ny == 0 && ctx.fy > 0.5f);
            return BlockState.asDirectional(BlockState.make(getId()), ctx.playerFacing, upside);
        }
        return baseState;
    }

    /**
     * Extra cells this block needs before placement is accepted (doors
     * need the cell above free). Return false to reject the placement.
     * Called with the target cell coordinates AFTER the base cell passed
     * the free-and-no-player-overlap checks.
     */
    public boolean canPlaceAt(BlockPlacement.BlockEditSink world, int x, int y, int z) {
        return true;
    }

    /**
     * Called after the main cell was placed. Multi-cell structures place
     * their other halves here (doors place the upper half). The main
     * cell's final state is passed in.
     */
    public void onPlaced(BlockPlacement.BlockEditSink world, int x, int y, int z, long placedState) {
    }

    /**
     * Called when this block is broken, after the cell itself was cleared.
     * Multi-cell structures remove their other halves here (doors remove
     * the opposite half). `brokenState` is the state the cell had.
     */
    public void onBroken(BlockPlacement.BlockEditSink world, int x, int y, int z, long brokenState) {
    }

    /**
     * Right-click interaction with an empty hand or any item (doors
     * toggle open). Return true when the click was consumed.
     */
    public boolean onUse(BlockPlacement.BlockEditSink world, int x, int y, int z, long state) {
        return false;
    }

    /**
     * Placement into an EXISTING cell occupied by `existingState` (the
     * current content of the cell the player is placing into). Returns
     * the state to write, or -1 when the placement should be rejected
     * (do nothing). Default: -1 — the generic path only places into
     * free cells. Slabs override to merge into doubles.
     */
    public long placeIntoExisting(BlockPlacement.BlockEditSink world, int x, int y, int z,
                                  long existingState, PlacementContext ctx) {
        return -1;
    }

    /**
     * State-aware model lookup. Directional blocks get one of 8 cached
     * variants (4 yaw x flip); everything else gets the base model.
     */
    public BlockModel getModel(long state) {
        if (model == null || !isDirectional()) return model;
        int f = BlockState.stairsFacing(state);
        int yaw = (f == BlockState.FACING_EAST)  ? 1 :
                  (f == BlockState.FACING_SOUTH) ? 2 :
                  (f == BlockState.FACING_WEST)  ? 3 : 0;
        boolean flip = BlockState.stairsUpside(state);
        // Variants are built eagerly in the constructor — the mesher pool
        // calls this concurrently and lazy init was an unsafe publication.
        return modelVariants[yaw * 2 + (flip ? 1 : 0)];
    }

    // ---- helpers ----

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

    /** State-aware texture lookup. Base implementation ignores state;
     *  directional cube blocks (pumpkin) override to rotate face textures. */
    public Texture getTextureForFace(int face, long state) {
        return getTextureForFace(face);
    }

    /** What middle-click pick should put in hand (DOOR_UPPER -> DOOR). */
    public BlockType pickResult() { return this; }

    /** Hidden from the creative inventory (structural halves like DOOR_UPPER). */
    public boolean hiddenFromInventory() { return false; }

    /** Every live texture this block owns (faces + model quads). One place
     *  for cleanup/reload/animation updates — enumerating fields by hand in
     *  three files already caused model textures to leak on cleanup. */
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
        t.initArrayLayers(1); // chunk-shader batching: one shared-array layer
        return t;
    }

    /**
     * Recreates any face textures whose GL ids were deleted by renderer
     * teardown. Enum constants hold Texture instances for the JVM's lifetime,
     * so they must survive world exit/re-enter cycles. No-op when live.
     */
    public static void reloadTextures() {
        for (BlockType b : values()) {
            b.forEachTexture(Texture::reload);
        }
    }

    private static Texture texture(String path, boolean animated) {
        if (animated) {
            AnimatedTexture t = new AnimatedTexture(path, 0.2f);
            t.initArrayLayers(t.frameCount()); // one layer per animation frame
            return t;
        }
        Texture t = new Texture(path);
        t.initArrayLayers(1);
        return t;
    }

    /** Animated texture with explicit playback: frame time in seconds and
     *  pingPong (0..N-1..1) vs linear loop. Pass null to auto-detect. */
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
        if (id < 0 || id >= ID_LOOKUP.length) return AIR; // safe fallback
        BlockType bt = ID_LOOKUP[id];
        return bt != null ? bt : AIR;
    }

    public int getId() {
        return id;
    }

    /** Render pass for chunk meshes. */
    public enum RenderLayer { OPAQUE, TRANSLUCENT }
}
