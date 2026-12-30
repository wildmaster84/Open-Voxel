package net.openvoxel.engine.world.block;

import net.openvoxel.engine.physics.AABB;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.BlockPlacement.BlockEditSink;
import net.openvoxel.engine.world.block.BlockPlacement.PlacementContext;
import net.openvoxel.engine.world.block.model.BlockModel;
import net.openvoxel.engine.world.block.model.BlockModelLoader;

import java.util.List;
import java.util.function.Consumer;

/**
 * One block. Subclasses live in {@code net.openvoxel.engine.world.block.blocks}
 * and own their identity, model, textures and behaviour; {@link BlockRegistry} is the
 * registry that hands out ids and instances.
 *
 * Geometry and collision both come from the model - a block that wants a
 * different shape builds a different {@link BlockModel} rather than branching
 * on a shape enum somewhere else.
 */
public abstract class Block {
    private static final Block[] NONE = new Block[0];
    private static final List<AABB> NO_BOXES = List.of();

    private int id = -1;
    private String name = "";
    private BlockModel model;

    /** Called once by {@link BlockRegistry#register}: binds identity and loads the model. */
    final void bind(int id, String name) {
        this.id = id;
        this.name = name;
        this.model = loadModel(name);
        buildModels();
    }

    private static BlockModel loadModel(String name) {
        String path = "models/blocks/" + name + ".json";
        if (Block.class.getClassLoader().getResource(path) == null) return null;
        try {
            return BlockModelLoader.load(path);
        } catch (Exception e) {
            System.err.println("[Block] No model for " + name + " (" + e.getMessage() + ")");
            return null;
        }
    }

    /** The model loaded from {@code models/blocks/<name>.json}, or null. */
    protected final BlockModel baseModel() { return model; }

    /** Override to build state variants from {@link #baseModel()}. */
    protected void buildModels() {}

    // ---- identity ----

    public final int getId() { return id; }
    public final String getName() { return name; }

    // ---- properties ----

    public boolean occludesLight() { return true; }
    public int lightOpacity() { return occludesLight() ? 15 : 0; }
    public int lightEmission() { return 0; }
    public boolean isSolid() { return true; }
    public boolean isLiquid() { return false; }
    public boolean isFallingBlock() { return false; }
    public boolean isFoliage() { return false; }
    public boolean isBurnable() { return false; }
    public boolean spreadsFire() { return isBurnable(); }
    public String soundGroup() { return "stone"; }
    public RenderLayer renderLayer() { return RenderLayer.OPAQUE; }
    public boolean isDirectional() { return false; }
    public boolean hasAxis() { return false; }
    public boolean isDoor() { return false; }
    public boolean hiddenFromInventory() { return false; }
    public Block pickResult() { return this; }
    /** Non-null only for liquids. */
    public LiquidProperties liquidProperties() { return null; }

    // ---- geometry ----

    /** Neighbour states by face index (0 top, 1 bottom, 2 left, 3 right, 4 front, 5 back). */
    public interface Neighbors {
        long state(int face);
    }

    private static final int[] FACE_DX = {0, 0, -1, 1, 0, 0};
    private static final int[] FACE_DY = {1, -1, 0, 0, 0, 0};
    private static final int[] FACE_DZ = {0, 0, 0, 0, -1, 1};

    /** Neighbour lookup backed by a world; out-of-range cells read as air. */
    public static Neighbors around(World world, int x, int y, int z) {
        return face -> world.getState(x + FACE_DX[face], y + FACE_DY[face], z + FACE_DZ[face]);
    }

    /** Model for a state. Null when the block has no geometry. */
    public BlockModel model(long state) { return model; }

    /** Neighbour-aware model (stair corners). */
    public BlockModel model(Neighbors neighbors, long state) { return model(state); }

    public List<AABB> collisionBoxes(long state) {
        BlockModel m = model(state);
        return m == null ? NO_BOXES : m.collisionBoxes;
    }

    public List<AABB> collisionBoxes(Neighbors neighbors, long state) {
        BlockModel m = model(neighbors, state);
        return m == null ? NO_BOXES : m.collisionBoxes;
    }

    /** True when the block hides the face of its neighbour (a full cube). */
    public boolean occludes(long state) {
        BlockModel m = model(state);
        return m != null && m.fullCube;
    }

    public Texture getTextureForFace(int face) {
        return model != null ? model.textureForFace(face) : null;
    }

    public Texture getTextureForFace(int face, long state) {
        BlockModel m = model(state);
        return m != null ? m.textureForFace(face) : null;
    }

    public void forEachTexture(Consumer<Texture> fn) {
        if (model == null) return;
        for (Texture tex : model.textures) {
            if (tex != null) fn.accept(tex);
        }
    }

    // ---- placement ----

    /** Blocks this block can sit on. Empty = anywhere. */
    public Block[] placeableOn() { return NONE; }

    public BlockPlacement.ReplacePolicy replacePolicy() {
        return BlockPlacement.ReplacePolicy.REPLACEABLE;
    }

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

    public boolean canPlaceAt(BlockEditSink world, int x, int y, int z) { return true; }

    public void onPlaced(BlockEditSink world, int x, int y, int z, long placedState) {}

    public void onBroken(BlockEditSink world, int x, int y, int z, long brokenState) {}

    public boolean onUse(BlockEditSink world, int x, int y, int z, long state) { return false; }

    public long placeIntoExisting(BlockEditSink world, int x, int y, int z,
                                  long existingState, PlacementContext ctx) {
        return -1;
    }

    // ---- scheduled tick ----

    /** Ticks until this block's scheduled tick fires. 0 = this block is never scheduled. */
    public int tickDelay() { return 0; }

    /** Called by the simulators when this block's scheduled tick fires. */
    public void onScheduledTick(BlockTick tick) {}
}
