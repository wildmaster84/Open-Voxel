package net.openvoxel.engine.particles;

import net.openvoxel.engine.util.Json;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Data-driven particle style, loaded from {@code resources/particles/<id>.json}
 * (the index file {@code particles/index.json} lists which files load).
 * Everything about a particle's look and motion lives here so new effects
 * are pure data — no engine changes.
 *
 * <pre>{
 *   "count": [14, 22],                        // burst size (burst mode)
 *   "rate": 0,                                // >0: emitter mode, particles/sec
 *   "lifetime": [0.5, 1.0],                   // seconds
 *   "size": [0.05, 0.10],                     // quad edge, blocks
 *   "shrink": true,                           // size -> 0 over life
 *   "gravity": 16,                            // blocks/s^2 (negative = rise)
 *   "drag": 0.98,                             // velocity kept per 1/60s
 *   "bounce": 0.35,                           // ground restitution (0 = none)
 *   "dieOnGround": true,                      // kill on solid contact instead
 *                                             // of passing through (weather)
 *   "stretch": 8,                             // quad height/width ratio along
 *                                             // WORLD up (rain streaks); 1 = square
 *   "velocity": { "base": [0, 3.5, 0],
 *                 "spread": [2.4, 2.0, 2.4] },
 *   "offset": [0.4, 0.4, 0.4],                // spawn jitter, blocks
 *   "color": { "from": "#texture",            // "#texture" = caller's tint
 *              "to": "#6b6b6b",               // optional lerp over life
 *              "variation": 0.18 },           // brightness jitter
 *   "alpha": [1.0, 0.6]                       // start -> end over life
 * }</pre>
 */
public final class ParticleDefinition {
    public String id;
    public int countMin = 8, countMax = 14;
    public float rate = 0;
    public float lifeMin = 0.4f, lifeMax = 0.9f;
    public float sizeMin = 0.04f, sizeMax = 0.08f;
    public boolean shrink = true;
    public float gravity = 16f;
    public float drag = 0.98f;
    public float bounce = 0.3f;
    public boolean dieOnGround;
    public float stretch = 1f;
    public float velX = 0, velY = 3.5f, velZ = 0;
    public float spreadX = 2.2f, spreadY = 1.8f, spreadZ = 2.2f;
    public float offX = 0.4f, offY = 0.4f, offZ = 0.4f;
    public int colorFrom = 0xFFFFFF;
    public int colorTo = -1;            // -1 = hold colorFrom
    public boolean colorFromTexture;    // from == "#texture"
    public float colorVariation = 0.12f;
    public float alphaStart = 1f, alphaEnd = 0f;

    private static final Map<String, ParticleDefinition> REGISTRY = new HashMap<>();
    private static boolean loaded;

    /** The def for an id, or null (unknown ids are silent no-ops at spawn). */
    public static ParticleDefinition get(String id) {
        ensureLoaded();
        return REGISTRY.get(id);
    }

    public static synchronized void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        try {
            List<Object> names = Json.arr(readJson("particles/index.json").get("files"));
            for (Object n : names) {
                String name = Json.str(n);
                try {
                    ParticleDefinition d = fromMap(name, readJson("particles/" + name + ".json"));
                    REGISTRY.put(d.id, d);
                } catch (Exception e) {
                    System.err.println("[particles] bad def " + name + ": " + e.getMessage());
                }
            }
        } catch (Exception e) {
            System.err.println("[particles] index.json missing/unreadable — no particle styles loaded");
        }
    }

    private static Map<String, Object> readJson(String path) throws Exception {
        try (InputStream in = ParticleDefinition.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("missing resource " + path);
            return Json.obj(Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
        }
    }

    private static ParticleDefinition fromMap(String name, Map<String, Object> j) {
        ParticleDefinition d = new ParticleDefinition();
        d.id = Json.str(j.getOrDefault("id", name));
        int[] count = intRange(j.get("count"), d.countMin, d.countMax);
        d.countMin = count[0]; d.countMax = count[1];
        d.rate = (float) Json.num(j.get("rate"), 0);
        float[] life = range(j.get("lifetime"), d.lifeMin, d.lifeMax);
        d.lifeMin = life[0]; d.lifeMax = life[1];
        float[] size = range(j.get("size"), d.sizeMin, d.sizeMax);
        d.sizeMin = size[0]; d.sizeMax = size[1];
        d.shrink = Json.bool(j.get("shrink"), true);
        d.gravity = (float) Json.num(j.get("gravity"), d.gravity);
        d.drag = (float) Json.num(j.get("drag"), d.drag);
        d.bounce = (float) Json.num(j.get("bounce"), d.bounce);
        d.dieOnGround = Json.bool(j.get("dieOnGround"), d.dieOnGround);
        d.stretch = (float) Json.num(j.get("stretch"), d.stretch);
        Map<String, Object> vel = Json.obj(j.get("velocity"));
        if (vel != null) {
            float[] base = vec(vel.get("base"), 0, 3.5f, 0);
            d.velX = base[0]; d.velY = base[1]; d.velZ = base[2];
            float[] spread = vec(vel.get("spread"), 2.2f, 1.8f, 2.2f);
            d.spreadX = spread[0]; d.spreadY = spread[1]; d.spreadZ = spread[2];
        }
        float[] off = vec(j.get("offset"), 0.4f, 0.4f, 0.4f);
        d.offX = off[0]; d.offY = off[1]; d.offZ = off[2];
        Map<String, Object> color = Json.obj(j.get("color"));
        if (color != null) {
            String from = Json.str(color.get("from"));
            if ("#texture".equalsIgnoreCase(from)) d.colorFromTexture = true;
            else if (from != null) d.colorFrom = parseHex(from, d.colorFrom);
            String to = Json.str(color.get("to"));
            if (to != null) d.colorTo = parseHex(to, d.colorFrom);
            d.colorVariation = (float) Json.num(color.get("variation"), d.colorVariation);
        }
        float[] alpha = range(j.get("alpha"), d.alphaStart, d.alphaEnd);
        d.alphaStart = alpha[0]; d.alphaEnd = alpha[1];
        return d;
    }

    private static int parseHex(String s, int def) {
        try {
            return (int) Long.parseLong(s.replace("#", ""), 16) & 0xFFFFFF;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static float[] range(Object o, float defMin, float defMax) {
        List<Object> a = Json.arr(o);
        if (a == null || a.isEmpty()) {
            if (o instanceof Number) {
                float v = ((Number) o).floatValue();
                return new float[]{v, v};
            }
            return new float[]{defMin, defMax};
        }
        float lo = (float) Json.num(a.get(0), defMin);
        float hi = a.size() > 1 ? (float) Json.num(a.get(1), lo) : lo;
        return new float[]{lo, hi};
    }

    private static int[] intRange(Object o, int defMin, int defMax) {
        float[] r = range(o, defMin, defMax);
        return new int[]{Math.round(r[0]), Math.round(r[1])};
    }

    private static float[] vec(Object o, float dx, float dy, float dz) {
        List<Object> a = Json.arr(o);
        if (a == null || a.size() < 3) return new float[]{dx, dy, dz};
        return new float[]{(float) Json.num(a.get(0), dx),
                (float) Json.num(a.get(1), dy), (float) Json.num(a.get(2), dz)};
    }

    private ParticleDefinition() {}
}
