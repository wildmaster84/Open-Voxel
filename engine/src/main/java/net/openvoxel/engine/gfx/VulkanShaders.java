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
import net.openvoxel.engine.world.block.Block;

final class VulkanShaders {
    private VulkanShaders() {}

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
        final Map<String, Uniform> uniforms;
        final int blockSize;
        final Map<String, String> samplers;
        Compiled(ByteBuffer v, ByteBuffer f, Map<String, Uniform> u, int bs, Map<String, String> s) {
            vertexSpv = v; fragmentSpv = f; uniforms = u; blockSize = bs; samplers = s;
        }
    }

    private static final Pattern UNIFORM = Pattern.compile("^\\s*uniform\\s+(\\w+)\\s+([^;]+);");

    static Compiled compile(String vertexSrc, String fragmentSrc) {
        LinkedHashMap<String, String> types = new LinkedHashMap<>();
        LinkedHashMap<String, String> samplers = new LinkedHashMap<>();
        collect(vertexSrc, types, samplers);
        collect(fragmentSrc, types, samplers);

        String[] rw = rewrite(vertexSrc, fragmentSrc);
        String v = rw[0], f = rw[1];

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
        return new Compiled(vSpv, fSpv, uniforms, std140Size(types), samplers);
    }

    static String[] rewrite(String vertexSrc, String fragmentSrc) {
        LinkedHashMap<String, String> types = new LinkedHashMap<>();
        LinkedHashMap<String, String> samplers = new LinkedHashMap<>();
        collect(vertexSrc, types, samplers);
        collect(fragmentSrc, types, samplers);
        String block = null;
        if (!types.isEmpty()) block = buildBlock(types);
        String v = inject(vertexSrc, block, samplers);
        v = remapZ(v);
        String f = inject(fragmentSrc, block, samplers);
        v = fixVersion(v);
        f = fixVersion(f);
        Map<String, Integer> iface = new LinkedHashMap<>();
        v = assignVertexOutLocations(v, iface);
        f = assignFragmentLocations(f, iface);
        return new String[]{v, f};
    }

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

    static ByteBuffer compileForBake(String src, int kind, String what) {
        return compileStage(src, kind, what);
    }

    private static void collect(String src, LinkedHashMap<String, String> types, Map<String, String> samplers) {
        for (String line : src.split("\n")) {
            Matcher m = UNIFORM.matcher(line);
            if (!m.matches()) continue;
            String type = m.group(1);
            if (type.startsWith("sampler")) {
                for (String name : m.group(2).split(",")) samplers.putIfAbsent(name.trim(), type);
                continue;
            }
            for (String name : m.group(2).split(",")) {
                name = name.trim();
                if (!name.isEmpty()) types.putIfAbsent(name, type);
            }
        }
    }

    private static String buildBlock(LinkedHashMap<String, String> types) {
        StringBuilder sb = new StringBuilder();
        sb.append("layout(std140, set=0, binding=0) uniform Uniforms {\n");
        for (Map.Entry<String, String> e : types.entrySet())
            sb.append("    ").append(e.getValue()).append(' ').append(e.getKey()).append(";\n");
        sb.append("};\n");
        return sb.toString();
    }

    private static String inject(String src, String block, Map<String, String> samplers) {
        List<String> out = new ArrayList<>();
        int insertAt = -1;
        for (String line : src.split("\n", -1)) {
            Matcher m = UNIFORM.matcher(line);
            if (!m.matches()) { out.add(line); continue; }
            String type = m.group(1);
            if (type.startsWith("sampler")) {
                for (String name : m.group(2).split(",")) {
                    int set = (block == null ? 0 : 1) + new ArrayList<>(samplers.keySet()).indexOf(name.trim());
                    out.add("layout(set=" + set + ", binding=0) uniform " + type + " " + name.trim() + ";");
                }
                continue;
            }
            if (insertAt < 0) insertAt = out.size();
        }
        if (block != null) {
            if (insertAt < 0) insertAt = out.size();
            for (String l : block.split("\n", -1)) out.add(insertAt++, l);
        }
        return String.join("\n", out);
    }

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
                                "gl_Position assignment spans lines; unsupported for Vulkan preprocessing:\n" + line);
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

    private static String fixVersion(String src) {
        return src.replaceFirst("(?m)^#version.*$", "#version 450 core");
    }

    private static final Pattern VARYING = Pattern.compile(
            "^\\s*(?:layout\\(\\s*location\\s*=\\s*(\\d+)\\s*\\)\\s*)?"
                    + "(?:(flat|smooth|noperspective|centroid)\\s+)?"
                    + "(in|out)\\s+(\\w+)\\s+(\\w+)\\s*;");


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
                } else {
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

    private static ByteBuffer compileStage(String src, int kind, String what) {
        try {
            return compileStageShaderc(src, kind, what);
        } catch (NoClassDefFoundError e) {
            throw new IllegalStateException("[vulkan] no baked SPIR-V for this shader and "
                    + "lwjgl-shaderc is not on the classpath; rebuild the client jar "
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
