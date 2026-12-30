package net.openvoxel.engine.world.block;

import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.world.block.blocks.AirBlock;
import net.openvoxel.engine.world.block.blocks.DoorBlock;
import net.openvoxel.engine.world.block.blocks.FallingBlock;
import net.openvoxel.engine.world.block.blocks.FireBlock;
import net.openvoxel.engine.world.block.blocks.GlassBlock;
import net.openvoxel.engine.world.block.blocks.LavaBlock;
import net.openvoxel.engine.world.block.blocks.LeavesBlock;
import net.openvoxel.engine.world.block.blocks.LogBlock;
import net.openvoxel.engine.world.block.blocks.PlantBlock;
import net.openvoxel.engine.world.block.blocks.PumpkinBlock;
import net.openvoxel.engine.world.block.blocks.SlabBlock;
import net.openvoxel.engine.world.block.blocks.SolidBlock;
import net.openvoxel.engine.world.block.blocks.StairsBlock;
import net.openvoxel.engine.world.block.blocks.TorchBlock;
import net.openvoxel.engine.world.block.blocks.WaterBlock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The block registry: the single place a block gets its id and its name.
 * Ids are saved in chunk state, so they never change - do not renumber.
 */
public final class BlockRegistry {
    private static final List<Block> ALL = new ArrayList<>();
    private static final Map<String, Block> BY_NAME = new HashMap<>();
    private static Block[] BY_ID = new Block[0];

    public static final Block AIR          = register(0,  "air",          new AirBlock());
    public static final Block BEDROCK      = register(1,  "bedrock",      new SolidBlock());
    public static final Block DIRT         = register(2,  "dirt",         new SolidBlock("dirt"));
    public static final Block GRASS        = register(3,  "grass",        new SolidBlock("grass"));
    public static final Block STONE        = register(4,  "stone",        new SolidBlock());
    public static final Block SAND         = register(5,  "sand",         new FallingBlock("sand"));
    public static final Block WATER        = register(6,  "water",        new WaterBlock());
    public static final Block SLAB         = register(7,  "slab",         new SlabBlock());
    public static final Block STAIR        = register(8,  "stair",        new StairsBlock());
    public static final Block GLASS        = register(9,  "glass",        new GlassBlock());
    public static final Block TORCH        = register(10, "torch",        new TorchBlock());
    public static final Block FLOWER       = register(11, "flower",       new PlantBlock());
    public static final Block TALLGRASS    = register(12, "tallgrass",    new PlantBlock());
    public static final Block PUMPKIN      = register(13, "pumpkin",      new PumpkinBlock());
    public static final Block OAK_LOG      = register(14, "oak_log",      new LogBlock());
    public static final Block OAK_LEAVES   = register(15, "oak_leaves",   new LeavesBlock());
    public static final Block GRAVEL       = register(16, "gravel",       new FallingBlock("gravel"));
    public static final Block SNOW         = register(17, "snow",         new SolidBlock("snow"));
    public static final Block SNOWY_GRASS  = register(18, "snowy_grass",  new SolidBlock("snow"));
    public static final Block LAVA         = register(19, "lava",         new LavaBlock());
    public static final Block DOOR         = register(20, "door",         new DoorBlock());
    public static final Block COAL_ORE     = register(22, "coal_ore",     new SolidBlock());
    public static final Block COPPER_ORE   = register(23, "copper_ore",   new SolidBlock());
    public static final Block IRON_ORE     = register(24, "iron_ore",     new SolidBlock());
    public static final Block GOLD_ORE     = register(25, "gold_ore",     new SolidBlock());
    public static final Block REDSTONE_ORE = register(26, "redstone_ore", new SolidBlock());
    public static final Block LAPIS_ORE    = register(27, "lapis_ore",    new SolidBlock());
    public static final Block DIAMOND_ORE  = register(28, "diamond_ore",  new SolidBlock());
    public static final Block EMERALD_ORE  = register(29, "emerald_ore",  new SolidBlock());
    public static final Block FIRE         = register(30, "fire",         new FireBlock());

    /** State value of an air cell. */
    public static final long AIR_STATE = BlockState.make(0);

    static {
        int maxId = 0;
        for (Block b : ALL) maxId = Math.max(maxId, b.getId());
        Block[] tmp = new Block[maxId + 1];
        for (Block b : ALL) tmp[b.getId()] = b;
        for (int i = 0; i < tmp.length; i++) if (tmp[i] == null) tmp[i] = AIR;
        BY_ID = tmp;
    }

    private static Block register(int id, String name, Block block) {
        block.bind(id, name);
        ALL.add(block);
        BY_NAME.put(name.toLowerCase(java.util.Locale.ROOT), block);
        return block;
    }

    private BlockRegistry() {}

    public static Block byId(int id) {
        return (id < 0 || id >= BY_ID.length) ? AIR : BY_ID[id];
    }

    public static Block byName(String name) {
        return name == null ? null : BY_NAME.get(name.toLowerCase(java.util.Locale.ROOT));
    }

    public static List<Block> all() {
        return Collections.unmodifiableList(ALL);
    }

    public static void reloadTextures() {
        for (Block b : ALL) b.forEachTexture(Texture::reload);
    }
}
