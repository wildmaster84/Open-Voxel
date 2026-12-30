package net.openvoxel.engine.world.block.blocks;

import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.world.block.Block;
import net.openvoxel.engine.world.block.model.BlockModel;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.RenderLayer;

/**
 * A block defined entirely by data: flags plus one model per
 * {@link BlockState#data(long) data value}. This is what a plugin block
 * becomes on both sides - the server owns the definition, the client gets
 * it over BLOCK_REGISTRY and builds one of these. Behaviour (growth,
 * drops, harvest) is server-side plugin code, not a subclass.
 *
 * <p>Data value 0 is the default state; a block with a single model
 * ignores the data value and always renders that model.
 */
public final class DataBlock extends Block {
    private final boolean solid;
    private final boolean foliage;
    private final boolean burnable;
    private final boolean occludesLight;
    private final int lightEmission;
    private final RenderLayer renderLayer;
    private final String soundGroup;
    private final int tickDelay;
    private final BlockModel[] models;
    private final Block[] placeableOn;

    public DataBlock(boolean solid, boolean foliage, boolean burnable,
                     boolean occludesLight, int lightEmission,
                     RenderLayer renderLayer, String soundGroup, int tickDelay,
                     BlockModel[] models, Block[] placeableOn) {
        this.solid = solid;
        this.foliage = foliage;
        this.burnable = burnable;
        this.occludesLight = occludesLight;
        this.lightEmission = Math.max(0, Math.min(15, lightEmission));
        this.renderLayer = renderLayer == null ? RenderLayer.OPAQUE : renderLayer;
        this.soundGroup = soundGroup == null ? "stone" : soundGroup;
        this.tickDelay = Math.max(0, tickDelay);
        this.models = models == null ? new BlockModel[0] : models;
        this.placeableOn = placeableOn == null ? new Block[0] : placeableOn;
    }

    @Override public boolean isSolid() { return solid; }
    @Override public boolean isFoliage() { return foliage; }
    @Override public boolean isBurnable() { return burnable; }
    @Override public boolean occludesLight() { return occludesLight; }
    @Override public int lightEmission() { return lightEmission; }
    @Override public RenderLayer renderLayer() { return renderLayer; }
    @Override public String soundGroup() { return soundGroup; }
    @Override public int tickDelay() { return tickDelay; }
    @Override public Block[] placeableOn() { return placeableOn; }

    /** The model for this state: data value indexes the variant list. */
    @Override public BlockModel model(long state) {
        if (models.length == 0) return null;
        if (models.length == 1) return models[0];
        int d = BlockState.data(state);
        return models[Math.max(0, Math.min(models.length - 1, d))];
    }

    @Override public Texture getTextureForFace(int face) {
        BlockModel m = model(0L);
        return m != null ? m.textureForFace(face) : null;
    }

    @Override public void forEachTexture(java.util.function.Consumer<Texture> fn) {
        for (BlockModel m : models) {
            if (m == null) continue;
            for (Texture tex : m.textures) {
                if (tex != null) fn.accept(tex);
            }
        }
    }
}
