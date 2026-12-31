package net.openvoxel.engine.world.block;

import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.world.block.model.BlockModel;
import net.openvoxel.engine.world.block.model.BlockModelLoader;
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
import net.openvoxel.engine.world.block.blocks.WorkstationBlock;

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
    public static final Block WORKSTATION  = register(31, "workstation",  new WorkstationBlock());

    /** State value of an air cell. */
    public static final long AIR_STATE = BlockState.make(0);

    /** Highest id that fits in {@link BlockState#TYPE_BITS}. */
    public static final int MAX_ID = (int) BlockState.TYPE_MASK;

    /**
     * Registers a block under an explicit id. Built-ins use this at class
     * init; plugin blocks use it at runtime (the server assigns the id and
     * the client registers the same one from BLOCK_REGISTRY).
     */
    public static synchronized Block register(int id, String name, Block block) {
        if (id < 0 || id > MAX_ID) {
            throw new IllegalArgumentException("block id out of range: " + id);
        }
        if (BY_NAME.containsKey(name.toLowerCase(java.util.Locale.ROOT))) {
            throw new IllegalArgumentException("duplicate block: " + name);
        }
        block.bind(id, name);
        ALL.add(block);
        BY_NAME.put(name.toLowerCase(java.util.Locale.ROOT), block);
        rebuildById();
        return block;
    }

    /** Registers a block under the next free id. */
    public static synchronized Block register(String name, Block block) {
        return register(nextFreeId(), name, block);
    }

    /** The lowest id above every registered block. */
    public static synchronized int nextFreeId() {
        int max = 0;
        for (Block b : ALL) max = Math.max(max, b.getId());
        return max + 1;
    }

    private static void rebuildById() {
        int maxId = 0;
        for (Block b : ALL) maxId = Math.max(maxId, b.getId());
        Block[] tmp = new Block[maxId + 1];
        for (Block b : ALL) tmp[b.getId()] = b;
        for (int i = 0; i < tmp.length; i++) if (tmp[i] == null) tmp[i] = AIR;
        BY_ID = tmp;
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

    // ---- server-synced (plugin) blocks ----

    /** One block definition as it travels over BLOCK_REGISTRY. */
    public static final class SyncedDef {
        public final int id;
        public final String name;
        /** Model paths, indexed by {@link BlockState#data(long)}. Empty = no model. */
        public final List<String> models;
        public final boolean solid;
        public final boolean foliage;
        public final boolean burnable;
        public final boolean occludesLight;
        public final int lightEmission;
        public final int renderLayer;
        public final String soundGroup;
        public final int tickDelay;
        public final List<String> placeableOn;

        public SyncedDef(int id, String name, List<String> models,
                         boolean solid, boolean foliage, boolean burnable,
                         boolean occludesLight, int lightEmission, int renderLayer,
                         String soundGroup, int tickDelay, List<String> placeableOn) {
            this.id = id;
            this.name = name;
            this.models = List.copyOf(models);
            this.solid = solid;
            this.foliage = foliage;
            this.burnable = burnable;
            this.occludesLight = occludesLight;
            this.lightEmission = lightEmission;
            this.renderLayer = renderLayer;
            this.soundGroup = soundGroup;
            this.tickDelay = tickDelay;
            this.placeableOn = List.copyOf(placeableOn);
        }
    }

    private static final List<Block> SYNCED = new ArrayList<>();

    /**
     * Replaces the synced (plugin) block set with {@code defs}. Mirrors
     * {@code Material.applySyncedRegistry}: switching servers cannot leave
     * a stale custom block behind. Models are loaded from the asset cache
     * (the server pushes the model JSON and its textures before this
     * packet arrives).
     */
    public static synchronized void applySynced(List<SyncedDef> defs) {
        for (Block b : SYNCED) {
            ALL.remove(b);
            BY_NAME.remove(b.getName().toLowerCase(java.util.Locale.ROOT));
        }
        SYNCED.clear();
        for (SyncedDef d : defs) {
            Block existing = BY_NAME.get(d.name.toLowerCase(java.util.Locale.ROOT));
            if (existing != null) {
                // A built-in owns the name: the server's definition wins
                // only if it is the same block (re-sync), never replaces one.
                continue;
            }
            Block atId = byId(d.id);
            if (atId != null && atId != AIR) {
                System.err.println("[Block] synced id " + d.id + " (" + d.name
                        + ") already taken by " + atId.getName() + " - skipped");
                continue;
            }
            BlockModel[] models = new BlockModel[d.models.size()];
            for (int i = 0; i < models.length; i++) {
                String path = d.models.get(i);
                if (path == null || path.isEmpty()) continue;
                try {
                    models[i] = BlockModelLoader.load(path);
                } catch (Exception e) {
                    System.err.println("[Block] synced model failed for " + d.name
                            + ": " + e.getMessage());
                }
            }
            Block[] on = new Block[d.placeableOn.size()];
            int n = 0;
            for (String name : d.placeableOn) {
                Block b = byName(name);
                if (b != null) on[n++] = b;
            }
            if (n != on.length) {
                Block[] trimmed = new Block[n];
                System.arraycopy(on, 0, trimmed, 0, n);
                on = trimmed;
            }
            RenderLayer layer = d.renderLayer == RenderLayer.TRANSLUCENT.ordinal()
                    ? RenderLayer.TRANSLUCENT : RenderLayer.OPAQUE;
            Block block = new net.openvoxel.engine.world.block.blocks.DataBlock(
                    d.solid, d.foliage, d.burnable, d.occludesLight,
                    d.lightEmission, layer, d.soundGroup, d.tickDelay,
                    models, on);
            register(d.id, d.name, block);
            SYNCED.add(block);
            net.openvoxel.engine.item.Material.registerBlockItem(block);
        }
    }

    /** The blocks currently registered from a server sync. */
    public static synchronized List<Block> synced() {
        return List.copyOf(SYNCED);
    }
}
