package net.openvoxel.engine.character;

import net.openvoxel.engine.util.Json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Imports BlockBench .bbmodel files as custom player models. Validates with
 * the same caps the auth server enforces at upload (defense in depth: the
 * network is never trusted), then bakes through the shared ModelBuilder.
 *
 * Supported subset: box-UV cubes (from/to/uv_offset) under named groups in
 * the outliner (group origin = pivot, nested groups compose pivots). Root-
 * level cubes render static. Group names bind animation (head, arm_l, ...).
 */
public final class CustomModel {

    // Same contract as the auth server's MODEL_LIMITS.
    private static final int MAX_CUBES = 128;
    private static final float MAX_CUBE_SIZE = 32f;
    private static final float HALF_FOOTPRINT = 24f;
    private static final float MIN_HEIGHT = 32f;
    private static final float MAX_TOP = 48f;
    private static final float MIN_Y = -4f;
    private static final int MAX_TEXTURE = 128;

    public static final class Loaded {
        public final ModelData data;
        public final String texturePath; // extracted embedded skin, or null for default
        /** Bone animations from the .bbmodel; empty when the file has none. */
        public final java.util.List<ModelAnimation> animations;
        Loaded(ModelData data, String texturePath, java.util.List<ModelAnimation> animations) {
            this.data = data; this.texturePath = texturePath;
            this.animations = animations != null ? animations : java.util.List.of();
        }
    }

    /** Parses + validates + bakes. Returns null (logging the reason) on any problem. */
    public static Loaded parse(String text) {
        Map<String, Object> root;
        try {
            root = Json.obj(Json.parse(text));
        } catch (Json.JsonException e) {
            System.out.println("[CustomModel] bad JSON: " + e.getMessage());
            return null;
        }
        if (root == null) { System.out.println("[CustomModel] not a .bbmodel object"); return null; }

        List<Object> elements = Json.arr(root.get("elements"));
        if (elements == null || elements.isEmpty()) {
            System.out.println("[CustomModel] missing elements");
            return null;
        }
        if (elements.size() > MAX_CUBES) {
            System.out.println("[CustomModel] too many cubes: " + elements.size());
            return null;
        }

        // Texture: physical size from the first texture entry (fallback: 2x
        // the UV resolution, which is how 128px skins pair with a 64 grid).
        Map<String, Object> res = Json.obj(root.get("resolution"));
        double resW = res != null ? Json.num(res.get("width"), 64) : 64;
        if (resW <= 0) resW = 64;
        int texW = (int) (resW * 2), texH = texW;
        String texturePath = null;

        List<Object> textures = Json.arr(root.get("textures"));
        if (textures != null && !textures.isEmpty()) {
            Map<String, Object> tex = Json.obj(textures.get(0));
            if (tex != null) {
                texW = (int) Json.num(tex.get("width"), texW);
                texH = (int) Json.num(tex.get("height"), texH);
                String source = Json.str(tex.get("source"));
                if (source != null && source.startsWith("data:image/png;base64,")) {
                    texturePath = extractTexture(source.substring("data:image/png;base64,".length()));
                }
            }
        }
        if (texW <= 0 || texH <= 0 || texW > MAX_TEXTURE || texH > MAX_TEXTURE) {
            System.out.println("[CustomModel] texture size out of range: " + texW + "x" + texH);
            return null;
        }
        // Pixels per model unit, in the Minecraft skin grid. MC box-UV layouts are
        // always authored on the classic 64x64 grid (head at 0,0; body 16,16; arms
        // 40,16; legs 0,16); the texture itself may be 64x64 or an HD multiple.
        // BlockBench's `resolution` field does NOT reliably reflect that grid — it
        // bumps to 128 when a 128px texture is loaded even though the uv_offset
        // values stay in the 64 grid — so scale directly from the texture width:
        // 1 unit = 1px on a 64-wide skin, 2px on a 128-wide skin.
        float pxPerUnit = (float) (texW / 64.0);

        // Index cubes by uuid. Value: {x0,y0,z0,x1,y1,z1, uvU, uvV, inflate} (uv in 64-grid units).
        Map<String, float[]> cubes = new HashMap<>();
        float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        int index = 0;
        for (Object eo : elements) {
            Map<String, Object> el = Json.obj(eo);
            if (el == null) continue;
            String elName = Json.str(el.get("name"));
            String elType = Json.str(el.get("type"));
            if (!Json.bool(el.get("box_uv"), false)) {
                System.out.println("[CustomModel] rejected: element '" + elName
                        + "' (" + index + ") is " + (elType != null ? elType : "not box UV")
                        + " — only box UV cubes are supported (convert meshes/sprites to cubes in BlockBench)");
                return null;
            }
            List<Object> from = Json.arr(el.get("from")), to = Json.arr(el.get("to"));
            if (from == null || from.size() != 3 || to == null || to.size() != 3) {
                System.out.println("[CustomModel] rejected: element '" + elName
                        + "' (" + index + ") has no from/to box bounds"
                        + (elType != null ? " (type '" + elType + "')" : "")
                        + " — meshes and sprites are not supported, only cubes");
                return null;
            }
            float[] c = new float[9];
            for (int a = 0; a < 3; a++) {
                c[a] = (float) Json.num(from.get(a), 0);
                c[a + 3] = (float) Json.num(to.get(a), 0);
                float size = c[a + 3] - c[a];
                if (!(size > 0) || size > MAX_CUBE_SIZE) {
                    System.out.println("[CustomModel] rejected: element '" + elName
                            + "' (" + index + ") has a bad size on axis " + a
                            + " (from " + c[a] + " to " + c[a + 3]
                            + ", size " + size + "; max " + MAX_CUBE_SIZE + "u)");
                    return null;
                }
            }
            if (Math.max(Math.abs(c[0]), Math.abs(c[3])) > HALF_FOOTPRINT ||
                Math.max(Math.abs(c[2]), Math.abs(c[5])) > HALF_FOOTPRINT) {
                System.out.println("[CustomModel] rejected: element '" + elName
                        + "' (" + index + ") is outside the footprint (|x|,|z| <= "
                        + HALF_FOOTPRINT + "u)");
                return null;
            }
            List<Object> uv = Json.arr(el.get("uv_offset"));
            c[6] = uv != null && uv.size() == 2 ? (float) Json.num(uv.get(0), 0) : 0f;
            c[7] = uv != null && uv.size() == 2 ? (float) Json.num(uv.get(1), 0) : 0f;
            c[8] = (float) Json.num(el.get("inflate"), 0); // overlay: geometry grows, UVs stay fixed
            minY = Math.min(minY, c[1]);
            maxY = Math.max(maxY, c[4]);
            String uuid = Json.str(el.get("uuid"));
            if (uuid != null) cubes.put(uuid, c);
            index++;
        }
        if (minY < MIN_Y || maxY - minY < MIN_HEIGHT || maxY > MAX_TOP) {
            System.out.println("[CustomModel] envelope violation: y " + minY + ".." + maxY);
            return null;
        }

        // BlockBench 5.0 moved group names/origins out of the outliner into
        // a top-level "groups" array (the outliner keeps only uuid+children).
        // Index that first; 4.x files keep the fields inline in the outliner.
        Map<String, Map<String, Object>> groupMeta = new HashMap<>();
        List<Object> groups = Json.arr(root.get("groups"));
        if (groups != null) {
            for (Object go : groups) {
                Map<String, Object> g = Json.obj(go);
                String guuid = g != null ? Json.str(g.get("uuid")) : null;
                if (guuid != null) groupMeta.put(guuid, g);
            }
        }

        // Walk the outliner: groups become parts (pivot = composed origins),
        // root-level cubes become one static part.
        ModelBuilder builder = new ModelBuilder(texW, texH, pxPerUnit);
        builder.beginPart("", 0, 0, 0); // static bucket for root cubes
        List<Object> outliner = Json.arr(root.get("outliner"));
        if (outliner != null) {
            for (Object entry : outliner)
                walk(entry, cubes, groupMeta, builder, 0, 0, 0, pxPerUnit);
        }

        // Animations: parse each entry; bad ones are skipped individually.
        java.util.List<ModelAnimation> animations = new java.util.ArrayList<>();
        List<Object> anims = Json.arr(root.get("animations"));
        if (anims != null) {
            for (Object ao : anims) {
                ModelAnimation a = ModelAnimation.parse(Json.obj(ao));
                if (a != null) animations.add(a);
            }
        }

        return new Loaded(builder.build(), texturePath, animations);
    }

    private static void walk(Object entry, Map<String, float[]> cubes,
                             Map<String, Map<String, Object>> groupMeta, ModelBuilder builder,
                             float px, float py, float pz, float pxPerUnit) {
        if (entry instanceof String) {
            float[] c = cubes.get(entry);
            if (c != null) builder.box(c[0], c[1], c[2], c[3], c[4], c[5],
                    c[6] * pxPerUnit, c[7] * pxPerUnit, c[8]);
            return;
        }
        Map<String, Object> group = Json.obj(entry);
        if (group == null) return;
        // 5.0: name/origin live in the top-level groups array; 4.x: inline.
        Map<String, Object> meta = groupMeta.getOrDefault(Json.str(group.get("uuid")), group);
        String groupUuid = Json.str(group.get("uuid"));
        List<Object> origin = Json.arr(meta.get("origin"));
        float gx = origin != null && origin.size() == 3 ? (float) Json.num(origin.get(0), 0) : 0f;
        float gy = origin != null && origin.size() == 3 ? (float) Json.num(origin.get(1), 0) : 0f;
        float gz = origin != null && origin.size() == 3 ? (float) Json.num(origin.get(2), 0) : 0f;
        float ax = px + gx, ay = py + gy, az = pz + gz;

        builder.beginPart(ModelData.normalizeName(Json.str(meta.get("name"))), groupUuid,
                ax / 16f, ay / 16f, az / 16f);
        List<Object> children = Json.arr(group.get("children"));
        if (children != null) {
            for (Object child : children) walk(child, cubes, groupMeta, builder, ax, ay, az, pxPerUnit);
        }
    }

    private static String extractTexture(String b64) {
        try {
            byte[] png = Base64.getDecoder().decode(b64);
            Path tmp = Path.of(System.getProperty("java.io.tmpdir"), "ov_custom_skin.png");
            Files.write(tmp, png);
            return tmp.toString();
        } catch (Exception e) {
            System.out.println("[CustomModel] embedded texture unreadable: " + e.getMessage());
            return null;
        }
    }

    private CustomModel() {}
}
