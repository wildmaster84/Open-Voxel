package net.openvoxel.engine.gfx;

/** Opaque compiled shader-program handle owned by a {@link Gfx} backend. */
public interface GfxProgram {
    /** Backend-native id, for callers not yet ported to the interface
     *  (Renderer's direct uniform calls). Removed once the port completes. */
    int nativeId();
}
