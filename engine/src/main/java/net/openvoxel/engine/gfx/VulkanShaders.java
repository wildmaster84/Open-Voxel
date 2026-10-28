package net.openvoxel.engine.gfx;

import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * GLSL→SPIR-V compilation for the Vulkan backend, honoring the Gfx
 * createProgram contract: the SAME GLSL 330 sources the GL backend
 * compiles. Loose uniform declarations are rewritten into one anonymous
 * std140 uniform block (binding 1) — anonymous block members are visible
 * under their own names, so shader bodies are untouched — and samplers
 * get an explicit binding. Uniform byte offsets are computed from the
 * parsed declarations with std140 rules: we generated the block, so we
 * know its layout without SPIR-V reflection.
 *
 * The block is the UNION of both stages' uniforms (vertex declarations
 * first, then fragment-only ones) and is injected identically into both
 * stages, so both SPIR-V modules agree on the interface.
 */
final class VulkanShaders {
    private VulkanShaders() {}

    /** One uniform: GLSL type + std140 offset/size in the merged block. */
    static final class Uniform {
        final String type;
        final int offset;
        final int size;
        Uniform(String type, int offset, int size) {
            this.type = type; this.offset = offset; this.size = size;
        }
    }

    static final class Compiled {
        final ByteBuffer vertexSpv;
        final ByteBuffer fragmentSpv;
        final Map<String, Uniform> uniforms; // name -> uniform (std140)
        final int blockSize;                 // std140 block size, 0 = no uniforms
        final boolean hasSampler;
        Compiled(ByteBuffer v, ByteBuffer f, Map<String, Uniform> u, int bs, boolean s) {
            vertexSpv = v; fragmentSpv = f; uniforms = u; blockSize = bs; hasSampler = s;
        }
    }

    /** `uniform TYPE a, b, c;` — declarator lists included (our sources use them). */
    private static final Pattern UNIFORM = Pattern.compile("^\\s*uniform\\s+(\\w+)\\s+([^;]+);");

    static Compiled compile(String vertexSrc, String fragmentSrc) {
        LinkedHashMap<String, String> types = new LinkedHashMap<>(); // name -> glsl type
        boolean hasSampler = collect(vertexSrc, types) | collect(fragmentSrc, types);

        String[] rw = rewrite(vertexSrc, fragmentSrc);
        String v = rw[0], f = rw[1];

        // Prefer build-time-baked SPIR-V (ShaderBake during mvn package) —
        // the shaded client jar excludes lwjgl-shaderc's ~11 MB of natives.
        String hash = pairHash(v, f);
        ByteBuffer vSpv = loadPrecompiled(hash, true);
        ByteBuffer fSpv = loadPrecompiled(hash, false);
        if (vSpv == null || fSpv == null) {
            if (vSpv != null) MemoryUtil.memFree(vSpv);
            if (fSpv != null) MemoryUtil.memFree(fSpv);
            vSpv = compileStage(v, Shaderc.shaderc_glsl_vertex_shader, "vertex");
            fSpv = compileStage(f, Shaderc.shaderc_glsl_fragment_shader, "fragment");
        }

        Map<String, Uniform> uniforms = layout(types);
        return new Compiled(vSpv, fSpv, uniforms, std140Size(types), hasSampler);
    }

    /** Applies the full GLSL→Vulkan rewrite pipeline (uniform merge, z
     *  remap, version bump, location assignment) without compiling. Shared
     *  with ShaderBake so baked keys match runtime lookups exactly. */
    static String[] rewrite(String vertexSrc, String fragmentSrc) {
        LinkedHashMap<String, String> types = new LinkedHashMap<>();
        collect(vertexSrc, types);
        collect(fragmentSrc, types);
        String block = null;
        if (!types.isEmpty()) block = buildBlock(types);
        String v = inject(vertexSrc, block);
        v = remapZ(v); // GL clip z [-w,w] → Vulkan [0,w]
        String f = inject(fragmentSrc, block);
        // GLSL 330 links varyings by name and has no binding on UBOs;
        // SPIR-V needs explicit locations and 450 for block bindings.
        v = fixVersion(v);
        f = fixVersion(f);
        Map<String, Integer> iface = new LinkedHashMap<>();
        v = assignVertexOutLocations(v, iface);
        f = assignFragmentLocations(f, iface);
        return new String[]{v, f};
    }

    /** Stable key for a rewritten pair: first 8 bytes of SHA-256, hex. */
    static String pairHash(String v, String f) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((v + "\0" + f).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) sb.append(Character.forDigit((d[i] >> 4) & 0xF, 16))
                    .append(Character.forDigit(d[i] & 0xF, 16));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    /** Loads baked SPIR-V from shaders/spv/<hash>.[v|f].spv, or null. */
    private static ByteBuffer loadPrecompiled(String hash, boolean vert) {
        String name = "shaders/spv/" + hash + (vert ? ".v.spv" : ".f.spv");
        java.io.InputStream in = VulkanShaders.class.getClassLoader().getResourceAsStream(name);
        if (in == null) return null;
        try (java.io.InputStream s = in) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int r; (r = s.read(buf)) > 0; ) bos.write(buf, 0, r);
            byte[] bytes = bos.toByteArray();
            ByteBuffer bb = MemoryUtil.memAlloc(bytes.length);
            bb.put(bytes).flip();
            return bb;
        } catch (java.io.IOException e) {
            return null;
        }
    }

    /** Bake entry point: compiles one rewritten stage via shaderc (build
     *  classpath only). */
    static ByteBuffer compileForBake(String src, int kind, String what) {
        return compileStage(src, kind, what);
    }

    /** Collects non-sampler uniform declarations into {@code types}
     *  (first-seen order; a name in both stages is one uniform).
     *  Returns whether any sampler was seen. */
    private static boolean collect(String src, LinkedHashMap<String, String> types) {
        boolean sampler = false;
        for (String line : src.split("\n")) {
            Matcher m = UNIFORM.matcher(line);
            if (!m.matches()) continue;
            String type = m.group(1);
            if (type.startsWith("sampler")) { sampler = true; continue; }
            for (String name : m.group(2).split(",")) {
                name = name.trim();
                if (!name.isEmpty()) types.putIfAbsent(name, type);
            }
        }
        return sampler;
    }

    private static String buildBlock(LinkedHashMap<String, String> types) {
        StringBuilder sb = new StringBuilder();
        sb.append("layout(std140, set=0, binding=0) uniform Uniforms {\n");
        for (Map.Entry<String, String> e : types.entrySet())
            sb.append("    ").append(e.getValue()).append(' ').append(e.getKey()).append(";\n");
        sb.append("};\n");
        return sb.toString();
    }

    /** Rewrites the source: sampler declarations gain binding 0, loose
     *  uniform declarations are removed, and the merged block is
     *  inserted where the first one was (all our sources declare
     *  uniforms before use). */
    private static String inject(String src, String block) {
        List<String> out = new ArrayList<>();
        int insertAt = -1;
        for (String line : src.split("\n", -1)) {
            Matcher m = UNIFORM.matcher(line);
            if (!m.matches()) { out.add(line); continue; }
            String type = m.group(1);
            if (type.startsWith("sampler")) {
                out.add("layout(set=1, binding=0) uniform " + type + " " + m.group(2) + ";");
                continue;
            }
            if (insertAt < 0) insertAt = out.size();
        }
        if (block != null) {
            if (insertAt < 0) insertAt = out.size(); // stage without its own uniforms
            for (String l : block.split("\n", -1)) out.add(insertAt++, l);
        }
        return String.join("\n", out);
    }

    /** Appends the GL→Vulkan depth-range remap after every gl_Position
     *  assignment (all our vertex shaders assign on one line). Handles
     *  the far-plane overlay trick too: original z=w maps to z'=w, the
     *  same NDC z=1.0 it had in GL. */
    private static String remapZ(String src) {
        StringBuilder out = new StringBuilder(src.length() + 96);
        for (String line : src.split("\n", -1)) {
            int idx = line.indexOf("gl_Position");
            if (idx >= 0) {
                int eq = line.indexOf('=', idx);
                if (eq >= 0) {
                    int semi = line.indexOf(';', eq);
                    if (semi < 0) {
                        throw new IllegalStateException(
                                "gl_Position assignment spans lines — unsupported for Vulkan preprocessing:\n" + line);
                    }
                    out.append(line, 0, semi + 1);
                    out.append(" gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5;");
                    out.append(line.substring(semi + 1));
                    out.append('\n');
                    continue;
                }
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }

    /** `#version 330 core` → `#version 450 core`. 450 is required for
     *  `binding` on uniform blocks; the 330 syntax we use is valid 450. */
    private static String fixVersion(String src) {
        return src.replaceFirst("(?m)^#version.*$", "#version 450 core");
    }

    /** Top-level varying declaration, optional layout/interpolation
     *  qualifiers: `[layout(location=N)] [flat|smooth|noperspective] (in|out) TYPE NAME;` */
    private static final Pattern VARYING = Pattern.compile(
            "^\\s*(?:layout\\(\\s*location\\s*=\\s*(\\d+)\\s*\\)\\s*)?"
                    + "(?:(flat|smooth|noperspective|centroid)\\s+)?"
                    + "(in|out)\\s+(\\w+)\\s+(\\w+)\\s*;");

    /** Assigns locations to unqualified vertex `out` declarations and
     *  records the stage interface (name → location). */
    private static String assignVertexOutLocations(String src, Map<String, Integer> iface) {
        StringBuilder sb = new StringBuilder(src.length() + 64);
        int next = 0;
        for (String line : src.split("\n", -1)) {
            Matcher m = VARYING.matcher(line);
            if (m.matches() && "out".equals(m.group(3))) {
                String name = m.group(5);
                int loc = m.group(1) != null ? Integer.parseInt(m.group(1)) : next;
                next = Math.max(next, loc + 1);
                iface.put(name, loc);
                if (m.group(1) == null) {
                    sb.append("layout(location=").append(loc).append(") ").append(line.trim()).append('\n');
                    continue;
                }
            }
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    /** Fragment `in` declarations get the location of the same-named vertex
     *  `out`; fragment `out` declarations get sequential locations. */
    private static String assignFragmentLocations(String src, Map<String, Integer> iface) {
        StringBuilder sb = new StringBuilder(src.length() + 64);
        int nextOut = 0;
        for (String line : src.split("\n", -1)) {
            Matcher m = VARYING.matcher(line);
            if (m.matches()) {
                String name = m.group(5);
                if ("in".equals(m.group(3))) {
                    Integer loc = iface.get(name);
                    if (loc == null) {
                        throw new IllegalStateException(
                                "fragment input '" + name + "' has no matching vertex output:\n" + line);
                    }
                    if (m.group(1) == null) {
                        sb.append("layout(location=").append(loc).append(") ").append(line.trim()).append('\n');
                        continue;
                    }
                } else { // out (fragment color attachments)
                    int loc = m.group(1) != null ? Integer.parseInt(m.group(1)) : nextOut;
                    nextOut = loc + 1;
                    if (m.group(1) == null) {
                        sb.append("layout(location=").append(loc).append(") ").append(line.trim()).append('\n');
                        continue;
                    }
                }
            }
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    // ---- std140 layout ----

    private static int alignOf(String type) {
        switch (type) {
            case "mat4": case "mat3": case "vec4": case "vec3": return 16;
            case "vec2": return 8;
            default: return 4; // float, int, bool
        }
    }

    private static int sizeOf(String type) {
        switch (type) {
            case "mat4": return 64;
            case "mat3": return 48;
            case "vec4": return 16;
            case "vec3": return 12;
            case "vec2": return 8;
            default: return 4;
        }
    }

    private static Map<String, Uniform> layout(LinkedHashMap<String, String> types) {
        Map<String, Uniform> out = new LinkedHashMap<>();
        int offset = 0;
        for (Map.Entry<String, String> e : types.entrySet()) {
            String type = e.getValue();
            int align = alignOf(type);
            offset = (offset + align - 1) & ~(align - 1);
            out.put(e.getKey(), new Uniform(type, offset, sizeOf(type)));
            offset += sizeOf(type);
        }
        return out;
    }

    private static int std140Size(LinkedHashMap<String, String> types) {
        if (types.isEmpty()) return 0;
        int offset = 0;
        for (String type : types.values()) {
            int align = alignOf(type);
            offset = (offset + align - 1) & ~(align - 1);
            offset += sizeOf(type);
        }
        return (offset + 15) & ~15;
    }

    // ---- shaderc ----

    private static ByteBuffer compileStage(String src, int kind, String what) {
        try {
            return compileStageShaderc(src, kind, what);
        } catch (NoClassDefFoundError e) {
            throw new IllegalStateException("[vulkan] no baked SPIR-V for this shader and "
                    + "lwjgl-shaderc is not on the classpath — rebuild the client jar "
                    + "(ShaderBake runs during mvn package)", e);
        }
    }

    private static ByteBuffer compileStageShaderc(String src, int kind, String what) {
        long compiler = Shaderc.shaderc_compiler_initialize();
        try {
            long result = Shaderc.shaderc_compile_into_spv(compiler, src, kind, what, "main", 0L);
            try {
                int status = Shaderc.shaderc_result_get_compilation_status(result);
                if (status != Shaderc.shaderc_compilation_status_success) {
                    String err = Shaderc.shaderc_result_get_error_message(result);
                    throw new RuntimeException("[vulkan] " + what + " shader SPIR-V compile failed:\n" + err
                            + "\n--- preprocessed source ---\n" + src);
                }
                long len = Shaderc.shaderc_result_get_length(result);
                ByteBuffer bytes = Shaderc.shaderc_result_get_bytes(result);
                ByteBuffer spv = MemoryUtil.memAlloc((int) len);
                spv.put(bytes).flip();
                return spv;
            } finally {
                Shaderc.shaderc_result_release(result);
            }
        } finally {
            Shaderc.shaderc_compiler_release(compiler);
        }
    }
}
