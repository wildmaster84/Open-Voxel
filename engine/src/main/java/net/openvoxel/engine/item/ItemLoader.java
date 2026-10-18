package net.openvoxel.engine.item;

import net.openvoxel.engine.util.Json;
import net.openvoxel.engine.world.block.BlockType;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Data-driven item definitions. Loads items/items.json from the classpath —
 * an array of objects:
 *   {
 *     "name": "book",                       // required, unique
 *     "id": 1,                              // optional; auto-assigned otherwise
 *     "model": "models/items/book.bbmodel", // optional; null -> flat icon
 *     "texture": "textures/items/book.png", // optional
 *     "maxStack": 16,                       // optional, default 64
 *     "tags": ["book"],                     // optional; containers filter on these
 *     "animated": false,                    // optional; model has the "animation" key
 *     "behavior": { "type": "none|place_block|place_entity|open_inventory",
 *                   "target": "BOOKSHELF" } // optional; target meaning per type
 *   }
 * The same engine jar ships to the server, so both sides load identical
 * definitions.
 */
public final class ItemLoader {
    public static final String DEFAULT_RESOURCE = "items/items.json";

    private static boolean blockItemsRegistered = false;

    /** Loads the bundled item definitions; returns how many were registered. */
    public static int loadDefaults() {
        byte[] bytes;
        try (InputStream in = ItemLoader.class.getClassLoader().getResourceAsStream(DEFAULT_RESOURCE)) {
            if (in == null) return 0; // no custom items — block items still work
            bytes = in.readAllBytes();
        } catch (Exception e) {
            System.out.println("[items] cannot read " + DEFAULT_RESOURCE + ": " + e.getMessage());
            return 0;
        }
        return loadJson(new String(bytes, StandardCharsets.UTF_8));
    }

    /** Registers every definition in a JSON array; returns the count. */
    public static int loadJson(String json) {
        List<Object> arr;
        try {
            arr = Json.arr(Json.parse(json));
        } catch (Json.JsonException e) {
            throw new IllegalArgumentException("bad items json: " + e.getMessage());
        }
        if (arr == null) throw new IllegalArgumentException("items json must be an array");
        int n = 0;
        for (Object o : arr) {
            loadDefinition(Json.obj(o));
            n++;
        }
        return n;
    }

    /** Registers one definition object. */
    public static Material loadDefinition(Map<String, Object> def) {
        if (def == null) throw new IllegalArgumentException("item definition must be an object");
        String name = Json.str(def.get("name"));
        int id = (int) Json.num(def.get("id"), 0);
        String model = Json.str(def.get("model"));
        String texture = Json.str(def.get("texture"));
        int maxStack = (int) Json.num(def.get("maxStack"), 64);
        boolean animated = Json.bool(def.get("animated"), false);

        Set<String> tags = new LinkedHashSet<>();
        List<Object> tagArr = Json.arr(def.get("tags"));
        if (tagArr != null) for (Object t : tagArr) {
            String s = Json.str(t);
            if (s != null && !s.isBlank()) tags.add(s);
        }

        Material.Behavior behavior = Material.Behavior.NONE;
        String target = null;
        Map<String, Object> b = Json.obj(def.get("behavior"));
        if (b != null) {
            String type = Json.str(b.get("type"));
            if (type != null) {
                if (type.equals("place_block"))         behavior = Material.Behavior.PLACE_BLOCK;
                else if (type.equals("place_entity"))   behavior = Material.Behavior.PLACE_ENTITY;
                else if (type.equals("open_inventory")) behavior = Material.Behavior.OPEN_INVENTORY;
                else if (type.equals("none"))           behavior = Material.Behavior.NONE;
                else throw new IllegalArgumentException("unknown behavior '" + type + "' on item " + name);
            }
            target = Json.str(b.get("target"));
        }

        return Material.register(name, id, model, texture, maxStack, tags, behavior, target, animated);
    }

    /** Implicit place-block item per BlockType (except AIR); idempotent. */
    public static synchronized int registerBlockItems() {
        if (blockItemsRegistered) return 0;
        blockItemsRegistered = true;
        int n = 0;
        for (BlockType b : BlockType.values()) {
            if (b == BlockType.AIR) continue;
            Material.registerBlockItem(b);
            n++;
        }
        return n;
    }
}
