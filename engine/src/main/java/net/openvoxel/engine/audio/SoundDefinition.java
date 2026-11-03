package net.openvoxel.engine.audio;

import net.openvoxel.engine.util.Json;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Data-driven sound style, loaded from {@code resources/sounds/<id>.json}
 * (the index file {@code sounds/index.json} lists which files load) — the
 * exact pattern ParticleDefinition uses.
 *
 * <h2>Inheritance</h2>
 * A def may name a {@code "parent"}: every field it leaves out is inherited
 * from the parent (which may itself have a parent). So one generic sound can
 * carry the files/volume, and per-material overrides tweak only what
 * differs:
 * <pre>{
 *   "parent": "block.break",     // inherit files, volume, distances...
 *   "pitch": 0.8                 // ...and just detune it
 * }</pre>
 *
 * <h2>Fallback</h2>
 * {@link #get} falls back by dropping the SECOND dot-segment until a def is
 * found: {@code block.stone.break} → {@code block.break} → {@code break}.
 * Groups with no def of their own play the generic one, so
 * {@code block.<group>.break|place|step} hooks never need per-group defs
 * unless a group actually sounds different.
 *
 * <h2>Full field list</h2>
 * <pre>{
 *   "parent": "block.break",                  // optional inheritance
 *   "files": ["grass_step1", "grass_step2"],  // variants under sounds/flac/,
 *                                            // one picked at random per play
 *   "volume": 0.8,                            // base gain
 *   "volumeJitter": 0.1,                      // random ± per play
 *   "pitch": 1.0,                             // playback rate multiplier
 *   "pitchJitter": 0.08,
 *   "refDistance": 4,                         // full-volume distance, blocks
 *   "maxDistance": 24,                        // silent beyond, blocks
 *   "category": "block",                      // block | entity | ui | music | ambient
 *   "loop": false                             // for attached/ambient loops
 * }</pre>
 */
public final class SoundDefinition {
    public String id;
    public String parent;
    public final List<String> files = new ArrayList<>();
    public float volume = 1f;
    public float volumeJitter = 0f;
    public float pitch = 1f;
    public float pitchJitter = 0f;
    public float refDistance = 4f;
    public float maxDistance = 24f;
    public String category = "block";
    public boolean loop;

    // ---- raw (pre-inheritance) parse state: unset = NaN / null ----
    private static final class Raw {
        String id, parent, category;
        final List<String> files = new ArrayList<>();
        float volume = Float.NaN, volumeJitter = Float.NaN;
        float pitch = Float.NaN, pitchJitter = Float.NaN;
        float refDistance = Float.NaN, maxDistance = Float.NaN;
        Boolean loop;
    }

    private static final Map<String, SoundDefinition> REGISTRY = new HashMap<>();

    /**
     * Resolved def for an id, with second-segment fallback
     * (block.stone.break → block.break). Null if nothing matches
     * (callers no-op, like particles).
     */
    public static SoundDefinition get(String id) {
        if (REGISTRY.isEmpty()) loadAll();
        SoundDefinition d = REGISTRY.get(id);
        while (d == null) {
            int first = id.indexOf('.');
            int second = id.indexOf('.', first + 1);
            if (first < 0 || second < 0) return null;   // no more to drop
            id = id.substring(0, first + 1) + id.substring(second + 1);
            d = REGISTRY.get(id);
        }
        return d;
    }

    /** Number of registered defs (debug overlay). */
    public static int count() {
        if (REGISTRY.isEmpty()) loadAll();
        return REGISTRY.size();
    }

    private static void loadAll() {
        Map<String, Raw> raw = new LinkedHashMap<>();
        try {
            Map<String, Object> index = readJson("sounds/index.json");
            for (Object name : Json.arr(index.get("files"))) {
                String n = Json.str(name);
                if (n == null) continue;
                try {
                    raw.put(n, parse(n, readJson("sounds/" + n + ".json")));
                } catch (Exception e) {
                    System.err.println("[sounds] bad def " + n + ": " + e.getMessage());
                }
            }
        } catch (Exception e) {
            System.err.println("[sounds] index.json missing/unreadable — no sound defs loaded");
            return;
        }

        // Resolve inheritance chains into concrete defs.
        for (Map.Entry<String, Raw> e : raw.entrySet()) {
            try {
                REGISTRY.put(e.getKey(), resolve(e.getValue(), raw));
            } catch (Exception ex) {
                System.err.println("[sounds] def " + e.getKey() + " skipped: " + ex.getMessage());
            }
        }
        System.out.println("[sounds] loaded " + REGISTRY.size() + " definitions");
    }

    /** Fill unset fields from the parent chain, then apply hard defaults. */
    private static SoundDefinition resolve(Raw r, Map<String, Raw> raw) {
        // Walk up the parent chain (cycle-guarded), then apply root-down:
        // the def itself wins over parents.
        List<Raw> chain = new ArrayList<>();
        Raw cur = r;
        chain.add(cur);
        while (cur.parent != null) {
            Raw p = raw.get(cur.parent);
            if (p == null)
                throw new IllegalArgumentException("unknown parent \"" + cur.parent + "\"");
            if (chain.size() >= 8)
                throw new IllegalArgumentException("parent chain too deep (cycle?)");
            chain.add(p);
            cur = p;
        }
        java.util.Collections.reverse(chain);
        SoundDefinition d = new SoundDefinition();
        d.id = r.id;
        d.parent = r.parent;
        for (Raw step : chain) apply(d, step);
        if (d.files.isEmpty())
            throw new IllegalArgumentException("no files (own or inherited)");
        return d;
    }

    private static void apply(SoundDefinition d, Raw r) {
        if (!r.files.isEmpty()) { d.files.clear(); d.files.addAll(r.files); }
        if (!Float.isNaN(r.volume))       d.volume = r.volume;
        if (!Float.isNaN(r.volumeJitter)) d.volumeJitter = r.volumeJitter;
        if (!Float.isNaN(r.pitch))        d.pitch = r.pitch;
        if (!Float.isNaN(r.pitchJitter)) d.pitchJitter = r.pitchJitter;
        if (!Float.isNaN(r.refDistance)) d.refDistance = r.refDistance;
        if (!Float.isNaN(r.maxDistance)) d.maxDistance = r.maxDistance;
        if (r.category != null)           d.category = r.category;
        if (r.loop != null)               d.loop = r.loop;
    }

    private static Map<String, Object> readJson(String path) throws Exception {
        try (InputStream in = SoundDefinition.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) throw new Exception("resource not found: " + path);
            byte[] b = in.readAllBytes();
            return Json.obj(Json.parse(new String(b, StandardCharsets.UTF_8)));
        }
    }

    private static Raw parse(String name, Map<String, Object> j) {
        Raw r = new Raw();
        r.id = name;
        r.parent = Json.str(j.get("parent"));
        List<Object> fs = Json.arr(j.get("files"));
        if (fs != null) {
            for (Object f : fs) {
                String s = Json.str(f);
                if (s != null) r.files.add(s);
            }
        }
        String single = Json.str(j.get("file"));
        if (single != null) r.files.add(single);
        r.volume = (float) Json.num(j.get("volume"), r.volume);
        r.volumeJitter = (float) Json.num(j.get("volumeJitter"), r.volumeJitter);
        r.pitch = (float) Json.num(j.get("pitch"), r.pitch);
        r.pitchJitter = (float) Json.num(j.get("pitchJitter"), r.pitchJitter);
        r.refDistance = (float) Json.num(j.get("refDistance"), r.refDistance);
        r.maxDistance = (float) Json.num(j.get("maxDistance"), r.maxDistance);
        r.category = Json.str(j.get("category"));
        r.loop = j.containsKey("loop")
                ? Boolean.valueOf(Json.bool(j.get("loop"), false)) : null;
        return r;
    }

    private SoundDefinition() {}
}
