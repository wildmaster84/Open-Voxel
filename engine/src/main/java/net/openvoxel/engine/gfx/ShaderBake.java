package net.openvoxel.engine.gfx;

import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Build-time SPIR-V baker. Runs during {@code mvn package} (client module,
 * process-classes) and writes {@code shaders/spv/<hash>.[v|f].spv} for
 * every program in {@link net.openvoxel.engine.rendering.ShaderSources#ALL},
 * so the shipped jar renders Vulkan without lwjgl-shaderc's natives.
 * The hashes are of the REWRITTEN GLSL (VulkanShaders.rewrite), matching
 * VulkanShaders.compile's runtime lookup.
 *
 * <p>Usage: {@code ShaderBake <classes-output-dir>} — writes into
 * {@code <dir>/shaders/spv/}.
 */
public final class ShaderBake {
    private ShaderBake() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            System.err.println("usage: ShaderBake <classes-output-dir>");
            System.exit(2);
        }
        Path out = Paths.get(args[0]).resolve("shaders").resolve("spv");
        Files.createDirectories(out);
        int baked = 0;
        for (String[] pair : net.openvoxel.engine.rendering.ShaderSources.ALL) {
            String[] rw = VulkanShaders.rewrite(pair[0], pair[1]);
            String hash = VulkanShaders.pairHash(rw[0], rw[1]);
            ByteBuffer v = VulkanShaders.compileForBake(rw[0], Shaderc.shaderc_glsl_vertex_shader,
                    hash + " vertex");
            ByteBuffer f = VulkanShaders.compileForBake(rw[1], Shaderc.shaderc_glsl_fragment_shader,
                    hash + " fragment");
            write(out.resolve(hash + ".v.spv"), v);
            write(out.resolve(hash + ".f.spv"), f);
            MemoryUtil.memFree(v);
            MemoryUtil.memFree(f);
            baked++;
        }
        System.out.println("[shaderbake] baked " + baked + " program pairs into " + out);
    }

    private static void write(Path path, ByteBuffer buf) throws Exception {
        byte[] bytes = new byte[buf.remaining()];
        buf.get(bytes);
        Files.write(path, bytes);
    }
}
