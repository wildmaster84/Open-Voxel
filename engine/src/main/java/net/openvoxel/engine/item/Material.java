package net.openvoxel.engine.item;

import net.openvoxel.engine.world.block.BlockRegistry;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.openvoxel.engine.world.block.Block;

public final class Material {
    public enum Behavior { NONE, PLACE_BLOCK, PLACE_ENTITY, OPEN_INVENTORY }

    public static final int BLOCK_ITEM_BASE = 10_000;
    public static final int MAX_STACK_LIMIT = 999;

    private static final Map<Integer, Material> BY_ID = new HashMap<>();
    private static final Map<String, Material> BY_NAME = new LinkedHashMap<>();
    private static int nextAutoId = 1;

    private final int id;
    private final String name;
    private final String modelPath;
    private final String texturePath;
    private final int maxStack;
    private final Set<String> tags;
    private final Behavior behavior;
    private final String behaviorTarget;
    private final boolean animated;
    private final Block block;
    private boolean syncedFromServer;

    private Material(int id, String name, String modelPath, String texturePath, int maxStack,
                     Set<String> tags, Behavior behavior, String behaviorTarget,
                     boolean animated, Block block) {
        this.id = id;
        this.name = name;
        this.modelPath = modelPath;
        this.texturePath = texturePath;
        this.maxStack = Math.max(1, Math.min(MAX_STACK_LIMIT, maxStack));
        this.tags = Collections.unmodifiableSet(new LinkedHashSet<>(tags));
        this.behavior = behavior;
        this.behaviorTarget = behaviorTarget;
        this.animated = animated;
        this.block = block;
    }

    public static synchronized Material register(String name, int explicitId, String modelPath,
                                                 String texturePath, int maxStack, Set<String> tags,
                                                 Behavior behavior, String behaviorTarget,
                                                 boolean animated) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("item needs a name");
        if (BY_NAME.containsKey(name)) throw new IllegalArgumentException("duplicate item: " + name);
        int id = explicitId > 0 ? explicitId : nextAutoId++;
        if (id >= BLOCK_ITEM_BASE)
            throw new IllegalArgumentException("item ids must stay below " + BLOCK_ITEM_BASE + ": " + name);
        if (BY_ID.containsKey(id))
            throw new IllegalArgumentException("item id " + id + " taken by " + BY_ID.get(id).name);
        Material m = new Material(id, name, modelPath, texturePath, maxStack,
                tags != null ? tags : Set.of(), behavior != null ? behavior : Behavior.NONE,
                behaviorTarget, animated, null);
        BY_ID.put(id, m);
        BY_NAME.put(name, m);
        return m;
    }

    public static synchronized Material registerBlockItem(Block b) {
        String name = "block:" + b.getName();
        Material existing = BY_NAME.get(name);
        if (existing != null) return existing;
        int id = BLOCK_ITEM_BASE + b.getId();
        Material m = new Material(id, name, null, null, 64, Set.of(),
                Behavior.PLACE_BLOCK, b.getName(), false, b);
        BY_ID.put(id, m);
        BY_NAME.put(name, m);
        return m;
    }

    public static final class SyncedDef {
        public final String name;
        public final int id;
        public final String modelPath;
        public final String texturePath;
        public final int maxStack;
        public final Set<String> tags;
        public final Behavior behavior;
        public final String behaviorTarget;
        public final boolean animated;

        public SyncedDef(String name, int id, String modelPath, String texturePath,
                         int maxStack, Set<String> tags, Behavior behavior,
                         String behaviorTarget, boolean animated) {
            this.name = name;
            this.id = id;
            this.modelPath = modelPath;
            this.texturePath = texturePath;
            this.maxStack = maxStack;
            this.tags = tags == null ? Set.of() : tags;
            this.behavior = behavior == null ? Behavior.NONE : behavior;
            this.behaviorTarget = behaviorTarget;
            this.animated = animated;
        }
    }

    private static final java.util.List<Material> syncedAdded = new java.util.ArrayList<>();
    private static final java.util.List<Material> syncedDisplaced = new java.util.ArrayList<>();

    public static synchronized void applySyncedRegistry(java.util.List<SyncedDef> defs) {
        java.util.List<Material> customs = new java.util.ArrayList<>();
        for (Material m : BY_NAME.values()) if (m.block() == null) customs.add(m);
        if (sameSet(defs)) return; 
        for (Material m : customs) {
            BY_ID.remove(m.id);
            BY_NAME.remove(m.name);
            if (!m.syncedFromServer) syncedDisplaced.add(m);
        }
        for (SyncedDef d : defs) {
            Material m = new Material(d.id, d.name, d.modelPath, d.texturePath, d.maxStack,
                    d.tags, d.behavior, d.behaviorTarget, d.animated, null);
            m.syncedFromServer = true;
            BY_ID.put(d.id, m);
            BY_NAME.put(d.name, m);
            syncedAdded.add(m);
        }
    }
	
    public static synchronized void clearSyncedRegistry() {
        for (Material m : syncedAdded) {
            BY_ID.remove(m.id);
            BY_NAME.remove(m.name);
        }
        syncedAdded.clear();
        for (Material m : syncedDisplaced) {
            BY_ID.put(m.id, m);
            BY_NAME.put(m.name, m);
        }
        syncedDisplaced.clear();
    }

    private static boolean sameSet(java.util.List<SyncedDef> defs) {
        int customs = 0;
        for (Material m : BY_NAME.values()) if (m.block() == null) customs++;
        if (customs != defs.size()) return false;
        for (SyncedDef d : defs) {
            Material m = BY_NAME.get(d.name);
            if (m == null || m.id != d.id || m.maxStack != d.maxStack
                    || m.animated != d.animated || m.behavior != d.behavior
                    || !java.util.Objects.equals(m.modelPath, d.modelPath)
                    || !java.util.Objects.equals(m.texturePath, d.texturePath)
                    || !java.util.Objects.equals(m.behaviorTarget, d.behaviorTarget)
                    || !m.tags.equals(d.tags)) return false;
        }
        return true;
    }

    public static Material byId(int id)         { return BY_ID.get(id); }
    public static Material byName(String name)  { return BY_NAME.get(name); }
    public static Collection<Material> all()    { return Collections.unmodifiableCollection(BY_NAME.values()); }

    // ---- accessors ----

    public int id()                 { return id; }
    public String itemName()        { return name; }
    public String modelPath()       { return modelPath; }
    public String texturePath()     { return texturePath; }
    public int maxStack()           { return maxStack; }
    public Set<String> tags()       { return tags; }
    public Behavior behavior()      { return behavior; }
    public String behaviorTarget()  { return behaviorTarget; }
    public boolean animated()       { return animated; }
    public Block block()        { return block; }
    public boolean isBlockItem()    { return block != null; }
}
