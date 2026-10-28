package net.openvoxel.engine.rendering;

import net.openvoxel.engine.gfx.Gfx;
import net.openvoxel.engine.gfx.GfxProgram;

/** Engine-facing shader program, backed by the active Gfx backend.
 *  Uniform setters live here so callers never touch backend APIs; uniform
 *  locations are cached per name (the old code re-queried every frame). */
public class ShaderProgram {
    private final GfxProgram program;

    public ShaderProgram(String vertexSource, String fragmentSource) {
        program = Gfx.get().createProgram(vertexSource, fragmentSource);
    }

    public void use() {
        Gfx.get().useProgram(program);
    }

    public void uniform1f(String name, float v) { Gfx.get().uniform1f(program, name, v); }
    public void uniform1i(String name, int v) { Gfx.get().uniform1i(program, name, v); }
    public void uniform3f(String name, float x, float y, float z) {
        Gfx.get().uniform3f(program, name, x, y, z);
    }
    public void uniform4f(String name, float x, float y, float z, float w) {
        Gfx.get().uniform4f(program, name, x, y, z, w);
    }
    public void uniformMatrix4(String name, float[] columnMajor16) {
        Gfx.get().uniformMatrix4(program, name, columnMajor16);
    }
    public void uniformMatrix4(String name, java.nio.FloatBuffer columnMajor16) {
        Gfx.get().uniformMatrix4(program, name, columnMajor16);
    }

    /** Backend-native id — used by Renderer's not-yet-ported direct GL
     *  calls. Removed when the Renderer port completes. */
    public int getProgramId() {
        return program.nativeId();
    }

    /** The backend handle, for callers that set uniforms/draw via Gfx
     *  directly (ChunkMesh frame uniforms). */
    public GfxProgram handle() {
        return program;
    }

    public void delete() {
        Gfx.get().deleteProgram(program);
    }
}
