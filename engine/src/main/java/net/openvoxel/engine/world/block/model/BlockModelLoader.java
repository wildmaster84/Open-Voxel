package net.openvoxel.engine.world.block.model;

import net.openvoxel.engine.physics.PhysicsEngine.AABB;
import net.openvoxel.engine.rendering.Texture;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Loads BlockBench-exported block model JSON.
 *
 * Supported subset:
 *  - "elements": boxes with from/to [0..16], optional single-axis rotation
 *  - "faces": { north/south/east/west/up/down: { uv: [x1,y1,x2,y2], texture: "#N" } }
 *  - "textures": { "0": "textures/blocks/xxx.png" } (BlockBench style texture map)
 *  - "openvoxel:collision_boxes": [[x0,y0,z0,x1,y1,z1], ...] in [0..1] space
 *  - "openvoxel:no_cull": true (cross shapes like flowers/torches)
 *
 * Minecraft/BlockBench model space is [0,16], Y-up (0 = bottom) — same
 * orientation as the engine, just scaled by /16. UVs are top-based in image
 * space; textures load vertically flipped (GL v=0 = image bottom), so v is
 * converted as v_gl = 1 - uv/16.
 * A tiny hand-rolled JSON parser keeps the engine dependency-free.
 */
public final class BlockModelLoader {
    private BlockModelLoader() {}

    /** Loads a model from the classpath, e.g. "models/blocks/torch.json". */
    public static BlockModel load(String path) {
        return parse(readResource(path));
    }

    // ---- tiny JSON parser (Map / List / String / Double / Boolean / null) ----

    static Object parseJson(String text) {
        Parser p = new Parser(text);
        Object v = p.parseValue();
        p.skipWs();
        if (p.pos < p.text.length()) throw p.err("trailing content");
        return v;
    }

    private static final class Parser {
        final String text;
        int pos;

        Parser(String text) { this.text = text; }

        Object parseValue() {
            skipWs();
            char c = peek();
            if (c == '{') return parseObject();
            if (c == '[') return parseArray();
            if (c == '"') return parseString();
            if (c == 't' || c == 'f') return parseBool();
            if (c == 'n') { expect("null"); return null; }
            return parseNumber();
        }

        Map<String, Object> parseObject() {
            expect("{");
            Map<String, Object> map = new HashMap<>();
            skipWs();
            if (peek() == '}') { pos++; return map; }
            while (true) {
                skipWs();
                String key = parseString();
                skipWs();
                expect(":");
                map.put(key, parseValue());
                skipWs();
                if (peek() == ',') { pos++; continue; }
                expect("}");
                return map;
            }
        }

        List<Object> parseArray() {
            expect("[");
            List<Object> list = new ArrayList<>();
            skipWs();
            if (peek() == ']') { pos++; return list; }
            while (true) {
                list.add(parseValue());
                skipWs();
                if (peek() == ',') { pos++; continue; }
                expect("]");
                return list;
            }
        }

        String parseString() {
            expect("\"");
            StringBuilder sb = new StringBuilder();
            while (true) {
                char c = next();
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    char e = next();
                    switch (e) {
                        case '"':  sb.append('"');  break;
                        case '\\': sb.append('\\'); break;
                        case '/':  sb.append('/');  break;
                        case 'b':  sb.append('\b'); break;
                        case 'f':  sb.append('\f'); break;
                        case 'n':  sb.append('\n'); break;
                        case 'r':  sb.append('\r'); break;
                        case 't':  sb.append('\t'); break;
                        case 'u':
                            sb.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
                            pos += 4;
                            break;
                        default: throw err("bad escape");
                    }
                } else {
                    sb.append(c);
                }
            }
        }

        Boolean parseBool() {
            if (text.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
            if (text.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
            throw err("bad bool");
        }

        Double parseNumber() {
            int start = pos;
            if (peek() == '-') pos++;
            while (pos < text.length() && "0123456789.eE+-".indexOf(text.charAt(pos)) >= 0) pos++;
            try {
                return Double.parseDouble(text.substring(start, pos));
            } catch (NumberFormatException e) {
                throw err("bad number at " + start);
            }
        }

        void skipWs() {
            while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) pos++;
        }

        char peek() {
            if (pos >= text.length()) throw err("unexpected end");
            return text.charAt(pos);
        }

        char next() {
            if (pos >= text.length()) throw err("unexpected end");
            return text.charAt(pos++);
        }

        void expect(String s) {
            if (!text.startsWith(s, pos)) throw err("expected '" + s + "'");
            pos += s.length();
        }

        IllegalArgumentException err(String msg) {
            return new IllegalArgumentException("JSON parse error at " + pos + ": " + msg);
        }
    }

    // ---- model baking ----

    @SuppressWarnings("unchecked")
    public static BlockModel parse(String json) {
        return bake(structure(json, BlockModelLoader::loadText));
    }

    private interface TextLoader { String load(String path); }

    private static String loadText(String path) {
        return readResource(path);
    }

    /** Single resource reader — load() and loadText() were copy-paste twins. */
    private static String readResource(String path) {
        InputStream in = BlockModelLoader.class.getClassLoader().getResourceAsStream(path);
        if (in == null) throw new IllegalArgumentException("Block model not found: " + path);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder(1024);
            int c;
            while ((c = r.read()) != -1) sb.append((char) c);
            return sb.toString();
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed reading block model " + path, e);
        }
    }

    /** Raw model structure with parent resolution (child overrides parent). */
    private static final class Structure {
        List<Object> elements;               // null = inherit parent's
        Map<String, Object> textures = new HashMap<>();
        List<Object> collisionBoxes;         // null = inherit / derive
        Boolean noCull;                      // null = inherit
    }

    @SuppressWarnings("unchecked")
    private static Structure structure(String json, TextLoader loader) {
        return structure(json, loader, new java.util.HashSet<>());
    }

    @SuppressWarnings("unchecked")
    private static Structure structure(String json, TextLoader loader, java.util.Set<String> visited) {
        Map<String, Object> root = (Map<String, Object>) parseJson(json);

        Structure s = new Structure();
        // Parent first: child fields override, textures merge (child wins).
        Object parent = root.get("parent");
        if (parent instanceof String) {
            String parentPath = (String) parent;
            if (!visited.add(parentPath)) {
                throw new IllegalArgumentException("Cyclic model parent chain: " + parentPath);
            }
            Structure p = structure(loader.load(parentPath), loader, visited);
            s.elements = p.elements;
            s.textures.putAll(p.textures);
            s.collisionBoxes = p.collisionBoxes;
            s.noCull = p.noCull;
        }

        if (root.containsKey("elements")) s.elements = (List<Object>) root.get("elements");
        Map<String, Object> texMap = (Map<String, Object>) root.get("textures");
        if (texMap != null) s.textures.putAll(texMap);
        if (root.containsKey("openvoxel:collision_boxes")) s.collisionBoxes = (List<Object>) root.get("openvoxel:collision_boxes");
        if (root.containsKey("openvoxel:no_cull")) s.noCull = Boolean.TRUE.equals(root.get("openvoxel:no_cull"));

        return s;
    }

    @SuppressWarnings("unchecked")
    private static BlockModel bake(Structure s) {
        Map<String, Texture> textures = new HashMap<>();
        for (Map.Entry<String, Object> e : s.textures.entrySet()) {
            Object v = e.getValue();
            if (v instanceof String) {
                String name = ((String) v).replaceFirst("^#", "");
                if (name.endsWith(".png")) {
                    try { textures.put(e.getKey(), Texture.loadAuto(name)); }
                    catch (Exception ex) {
                        System.err.println("[BlockModelLoader] missing texture '" + name
                                + "' (referenced as '" + e.getKey() + "'): " + ex.getMessage());
                    }
                }
            }
        }

        List<Object> elements = s.elements;
        List<float[]> quads = new ArrayList<>();
        List<Texture> quadTex = new ArrayList<>();
        float minx = 0, miny = 0, minz = 0, maxx = 1, maxy = 1, maxz = 1;
        boolean anyBox = false;

        if (elements != null) {
            float mnX = Float.MAX_VALUE, mnY = Float.MAX_VALUE, mnZ = Float.MAX_VALUE;
            float mxX = -Float.MAX_VALUE, mxY = -Float.MAX_VALUE, mxZ = -Float.MAX_VALUE;

            for (Object eo : elements) {
                Map<String, Object> el = (Map<String, Object>) eo;
                List<Object> fromL = (List<Object>) el.get("from");
                List<Object> toL = (List<Object>) el.get("to");
                if (fromL == null || toL == null) continue;

                float[] f = floats(fromL, 3);
                float[] t = floats(toL, 3);

                // MC model space: [0,16], Y-up. Engine: [0,1], Y-up.
                float x0 = f[0] / 16f, y0 = f[1] / 16f, z0 = f[2] / 16f;
                float x1 = t[0] / 16f, y1 = t[1] / 16f, z1 = t[2] / 16f;
                if (x0 > x1) { float tmp = x0; x0 = x1; x1 = tmp; }
                if (y0 > y1) { float tmp = y0; y0 = y1; y1 = tmp; }
                if (z0 > z1) { float tmp = z0; z0 = z1; z1 = tmp; }

                Rotation rot = parseRotation((Map<String, Object>) el.get("rotation"));
                anyBox = true;

                // Zero-thickness elements (cross planes): north/south (etc.) faces
                // are coplanar and z-fight. The engine renders without backface
                // culling, so a single quad is already double-sided — emit only
                // one face of each coplanar pair.
                boolean flatX = Math.abs(x1 - x0) < 1e-6f;
                boolean flatY = Math.abs(y1 - y0) < 1e-6f;
                boolean flatZ = Math.abs(z1 - z0) < 1e-6f;

                Map<String, Object> faces = (Map<String, Object>) el.get("faces");
                if (faces == null) continue;

                for (Map.Entry<String, Object> fe : faces.entrySet()) {
                    String fn = fe.getKey();
                    if (flatZ && "south".equals(fn)) continue;
                    if (flatX && "east".equals(fn)) continue;
                    if (flatY && "up".equals(fn)) continue;
                    Map<String, Object> fd = (Map<String, Object>) fe.getValue();
                    Texture tex = faceTexture(fd, textures);
                    if (tex == null) continue;
                    float[] uv = faceUv(fd);
                    float[] q = buildQuad(fe.getKey(), x0, y0, z0, x1, y1, z1, uv, rot);
                    if (q == null) continue;
                    // Bounds from the final (possibly rotated) vertices.
                    for (int v = 0; v < 6; v++) {
                        mnX = Math.min(mnX, q[v*5]);   mnY = Math.min(mnY, q[v*5+1]); mnZ = Math.min(mnZ, q[v*5+2]);
                        mxX = Math.max(mxX, q[v*5]);   mxY = Math.max(mxY, q[v*5+1]); mxZ = Math.max(mxZ, q[v*5+2]);
                    }
                    quads.add(q);
                    quadTex.add(tex);
                }
            }

            // Only trust the accumulated bounds when a quad actually emitted;
            // a model whose faces all failed would otherwise produce a
            // MAX_VALUE/-MAX_VALUE AABB (world-covering collision box).
            if (anyBox && !quads.isEmpty()) {
                minx = mnX; miny = mnY; minz = mnZ;
                maxx = mxX; maxy = mxY; maxz = mxZ;
            }
        }

        // Collision: explicit boxes win; else derived from geometry bounds.
        List<AABB> boxes = parseCollisionBoxes(s.collisionBoxes);
        if (boxes == null) {
            boxes = new ArrayList<>(1);
            boxes.add(new AABB(minx, miny, minz, maxx, maxy, maxz));
        }

        boolean noCull = Boolean.TRUE.equals(s.noCull);
        AABB bounds = new AABB(minx, miny, minz, maxx, maxy, maxz);

        return new BlockModel(quads.toArray(new float[0][]), boxes,
                quadTex.toArray(new Texture[0]), noCull, bounds);
    }

    private static Texture faceTexture(Map<String, Object> fd, Map<String, Texture> textures) {
        Object ref = fd.get("texture");
        if (ref instanceof String) {
            String r = ((String) ref).replaceFirst("^#", "");
            Texture t = textures.get(r);
            if (t != null) return t;
            if (r.endsWith(".png")) {
                try {
                    Texture mt = new Texture(r);
                    // Chunk-shader batching: model textures join the shared
                    // array so their faces merge into the chunk's single
                    // static draw. Only 16x16 tiles fit the array layers.
                    if (mt.getWidth() == 16 && mt.getHeight() == 16) {
                        mt.initArrayLayers(1);
                    } else {
                        System.err.println("[BlockModelLoader] non-16x16 model texture"
                                + " cannot join the texture array (renders wrong): " + r
                                + " " + mt.getWidth() + "x" + mt.getHeight());
                    }
                    return mt;
                } catch (Exception e) { return null; }
            }
        }
        return null;
    }

    private static float[] faceUv(Map<String, Object> fd) {
        Object uvObj = fd.get("uv");
        if (uvObj instanceof List) {
            List<Object> uv = (List<Object>) uvObj;
            if (uv.size() == 4) {
                return new float[]{
                    ((Number) uv.get(0)).floatValue(), ((Number) uv.get(1)).floatValue(),
                    ((Number) uv.get(2)).floatValue(), ((Number) uv.get(3)).floatValue() };
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static List<AABB> parseCollisionBoxes(List<Object> cb) {
        if (cb == null) return null;
        List<AABB> boxes = new ArrayList<>();
        for (Object o : cb) {
            List<Object> b = (List<Object>) o;
            if (b.size() == 6) {
                float[] v = floats(b, 6);
                boxes.add(new AABB(v[0], v[1], v[2], v[3], v[4], v[5]));
            }
        }
        return boxes;
    }

    private static float[] floats(List<Object> list, int n) {
        float[] out = new float[n];
        for (int i = 0; i < n && i < list.size(); i++) {
            out[i] = ((Number) list.get(i)).floatValue();
        }
        return out;
    }

    // ---- element rotation (MC/BlockBench format) ----

    /** Single-axis element rotation around an origin point, MC model format. */
    private static final class Rotation {
        float ox, oy, oz;  // origin in [0,1] block space
        int axis;          // 0=x, 1=y, 2=z
        float cos, sin;
        float rescale;     // sec(angle) on perpendicular axes when rescale=true
    }

    @SuppressWarnings("unchecked")
    private static Rotation parseRotation(Map<String, Object> r) {
        if (r == null) return null;
        Object angleObj = r.get("angle");
        Object axisObj = r.get("axis");
        if (!(angleObj instanceof Number) || !(axisObj instanceof String)) return null;

        Rotation rot = new Rotation();
        float angle = (float) Math.toRadians(((Number) angleObj).floatValue());
        rot.cos = (float) Math.cos(angle);
        rot.sin = (float) Math.sin(angle);
        switch ((String) axisObj) {
            case "x": rot.axis = 0; break;
            case "y": rot.axis = 1; break;
            default:  rot.axis = 2; break;
        }
        Object origin = r.get("origin");
        if (origin instanceof List) {
            float[] o = floats((List<Object>) origin, 3);
            rot.ox = o[0] / 16f; rot.oy = o[1] / 16f; rot.oz = o[2] / 16f;
        } else {
            rot.ox = rot.oy = rot.oz = 0.5f;
        }
        // MC rescale keeps rotated shapes at their original size (45° -> x1.414).
        rot.rescale = Boolean.TRUE.equals(r.get("rescale")) && Math.abs(rot.cos) > 1e-4f
                ? 1f / rot.cos : 1f;
        return rot;
    }

    /**
     * Rotates a point around the rotation origin (right-hand rule, +axis),
     * then applies MC's rescale: the two perpendicular components of the
     * rotated offset are scaled by sec(angle), so a 45°-rotated plane still
     * spans its original axis-aligned extent (corner-to-corner for crosses).
     */
    private static void rotateCorner(Rotation r, float[] p) {
        float x = p[0] - r.ox, y = p[1] - r.oy, z = p[2] - r.oz;
        float nx, ny, nz;
        switch (r.axis) {
            case 0:  // around X: +Y -> +Z
                nx = x;
                ny = (y * r.cos - z * r.sin) * r.rescale;
                nz = (y * r.sin + z * r.cos) * r.rescale;
                break;
            case 1:  // around Y: +Z -> +X
                nx = (x * r.cos + z * r.sin) * r.rescale;
                ny = y;
                nz = (-x * r.sin + z * r.cos) * r.rescale;
                break;
            default: // around Z: +X -> +Y
                nx = (x * r.cos - y * r.sin) * r.rescale;
                ny = (x * r.sin + y * r.cos) * r.rescale;
                nz = z;
                break;
        }
        p[0] = nx + r.ox; p[1] = ny + r.oy; p[2] = nz + r.oz;
    }

    /**
     * Builds a 6-vertex quad for one face of a box, matching the engine's
     * (c0,c1,c2, c0,c2,c3) tri layout. UVs converted from [0,16] to [0,1].
     * Optional rotation is applied to corner positions (UVs stay on the face).
     */
    private static float[] buildQuad(String faceName, float x0, float y0, float z0,
                                     float x1, float y1, float z1, float[] uv, Rotation rot) {
        // MC uv is [u1,v1,u2,v2] in [0,16], top-based in image space.
        // Textures load vertically flipped (GL v=0 = image bottom), so
        // v_gl = 1 - v_mc/16. vTop = image row uv[1], vBottom = image row uv[3].
        float u0 = 0f, u1 = 1f, vT = 1f, vB = 0f;
        if (uv != null) {
            u0 = uv[0] / 16f; u1 = uv[2] / 16f;
            vT = 1f - uv[1] / 16f;
            vB = 1f - uv[3] / 16f;
        }

        // 4 corners + their UVs per face (positions may then be rotated).
        float[][] c; // [corner][x,y,z]
        float[][] t; // [corner][u,v]
        switch (faceName) {
            case "up":    // v axis along z: v_mc uv[1] at z0, uv[3] at z1
                c = new float[][]{{x0,y1,z0},{x1,y1,z0},{x1,y1,z1},{x0,y1,z1}};
                t = new float[][]{{u0,vT},{u1,vT},{u1,vB},{u0,vB}};
                break;
            case "down":
                c = new float[][]{{x0,y0,z1},{x1,y0,z1},{x1,y0,z0},{x0,y0,z0}};
                t = new float[][]{{u0,vT},{u1,vT},{u1,vB},{u0,vB}};
                break;
            case "north": // z0 face: u along x, v along y
                c = new float[][]{{x0,y0,z0},{x1,y0,z0},{x1,y1,z0},{x0,y1,z0}};
                t = new float[][]{{u0,vB},{u1,vB},{u1,vT},{u0,vT}};
                break;
            case "south": // z1 face
                c = new float[][]{{x1,y0,z1},{x0,y0,z1},{x0,y1,z1},{x1,y1,z1}};
                t = new float[][]{{u0,vB},{u1,vB},{u1,vT},{u0,vT}};
                break;
            case "west":  // x0 face: u along z
                c = new float[][]{{x0,y0,z1},{x0,y0,z0},{x0,y1,z0},{x0,y1,z1}};
                t = new float[][]{{u0,vB},{u1,vB},{u1,vT},{u0,vT}};
                break;
            case "east":  // x1 face
                c = new float[][]{{x1,y0,z0},{x1,y0,z1},{x1,y1,z1},{x1,y1,z0}};
                t = new float[][]{{u0,vB},{u1,vB},{u1,vT},{u0,vT}};
                break;
            default:
                return null;
        }

        if (rot != null) {
            for (float[] p : c) rotateCorner(rot, p);
        }
        return quad(c[0][0],c[0][1],c[0][2], t[0][0],t[0][1],
                    c[1][0],c[1][1],c[1][2], t[1][0],t[1][1],
                    c[2][0],c[2][1],c[2][2], t[2][0],t[2][1],
                    c[3][0],c[3][1],c[3][2], t[3][0],t[3][1]);
    }

    private static float[] quad(float x0,float y0,float z0, float u0,float v0,
                                float x1,float y1,float z1, float u1,float v1,
                                float x2,float y2,float z2, float u2,float v2,
                                float x3,float y3,float z3, float u3,float v3) {
        return new float[]{
            x0,y0,z0,u0,v0,  x1,y1,z1,u1,v1,  x2,y2,z2,u2,v2,
            x0,y0,z0,u0,v0,  x2,y2,z2,u2,v2,  x3,y3,z3,u3,v3
        };
    }
}
