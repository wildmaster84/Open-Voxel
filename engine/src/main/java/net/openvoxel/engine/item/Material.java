package net.openvoxel.engine.item;

import net.openvoxel.engine.world.block.BlockType;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Item registry — the item counterpart of BlockType. Int ids on the wire,
 * string names on top. Definitions are data-driven (items/items.json, see
 * ItemLoader); every BlockType also gets an implicit place-block item so
 * the existing block gameplay flows through the same system.
 *
 * Id space: regular items take ids from 1 up (explicit or auto); block
 * items live at BLOCK_ITEM_BASE + blockType.getId() so the two never
 * collide.
 */
public final class Material {
    public enum Behavior { NONE, PLACE_BLOCK, PLACE_ENTITY, OPEN_INVENTORY }

    public static final int BLOCK_ITEM_BASE = 10_000;
    public static final int MAX_STACK_LIMIT = 999;

    private static final Map<Integer, Material> BY_ID = new HashMap<>();
    private static final Map<String, Material> BY_NAME = new LinkedHashMap<>();
    private static int nextAutoId = 1;

    private final int id;
    private final String name;
    private final String modelPath;    // .bbmodel; null -> flat texture icon
    private final String texturePath;  // null -> block items fall back to the block's own texture
    private final int maxStack;
    private final Set<String> tags;    // e.g. "book", "potion" — containers filter on these
    private final Behavior behavior;
    private final String behaviorTarget; // block name / entity type / inventory id
    private final boolean animated;      // model carries the single "animation" key
    private final BlockType block;       // non-null only for implicit block items
    /** True when learned from a server ITEM_REGISTRY push (cleared on leave). */
    private boolean syncedFromServer;

    private Material(int id, String name, String modelPath, String texturePath, int maxStack,
                     Set<String> tags, Behavior behavior, String behaviorTarget,
                     boolean animated, BlockType block) {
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

    // ---- registry ----

    /** Registers an item definition. explicitId <= 0 auto-assigns. */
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

    /** The implicit place-block item for a BlockType; idempotent. */
    public static synchronized Material registerBlockItem(BlockType b) {
        String name = "block:" + b.name().toLowerCase(Locale.ROOT);
        Material existing = BY_NAME.get(name);
        if (existing != null) return existing;
        int id = BLOCK_ITEM_BASE + b.getId();
        Material m = new Material(id, name, null, null, 64, Set.of(),
                Behavior.PLACE_BLOCK, b.name(), false, b);
        BY_ID.put(id, m);
        BY_NAME.put(name, m);
        return m;
    }

    // ---- server-synced registry (v12) ----

    /** One custom-material definition from the server's ITEM_REGISTRY push. */
    public static final class SyncedDef {
        public final String name;
        public final int id;
        public final String modelPath;      // null = none
        public final String texturePath;    // null = none
        public final int maxStack;
        public final Set<String> tags;
        public final Behavior behavior;
        public final String behaviorTarget; // null = none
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

    /** Customs learned from the current server (removed on leave). */
    private static final java.util.List<Material> syncedAdded = new java.util.ArrayList<>();
    /** Locally-registered customs displaced by a server push (restored on
     *  leave so the integrated server's registry comes back intact). */
    private static final java.util.List<Material> syncedDisplaced = new java.util.ArrayList<>();

    /** v12: applies the server's custom-material set for THIS connection.
     *  The push is authoritative — joining a different server replaces the
     *  synced set instead of colliding with leftovers from the previous
     *  session (singleplayer -> multiplayer used to crash on id conflicts).
     *  An identical re-send (the integrated server shares this JVM registry)
     *  is a no-op. Call at join, before any stack-bearing packet. */
    public static synchronized void applySyncedRegistry(java.util.List<SyncedDef> defs) {
        java.util.List<Material> customs = new java.util.ArrayList<>();
        for (Material m : BY_NAME.values()) if (m.block() == null) customs.add(m);
        if (sameSet(defs)) return; // same server (or integrated resend)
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

    /** Drops the current server's synced materials and restores the local
     *  baseline. Call when leaving a multiplayer session; no-op in
     *  singleplayer (the integrated registry IS the local baseline). */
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

    /** True when the registry's custom set already matches the push exactly. */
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
    /** The block this item places, or null for non-block items. */
    public BlockType block()        { return block; }
    public boolean isBlockItem()    { return block != null; }
}
