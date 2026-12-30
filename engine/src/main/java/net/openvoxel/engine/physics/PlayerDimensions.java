package net.openvoxel.engine.physics;

import net.openvoxel.engine.world.block.Block;

public final class PlayerDimensions {
    private PlayerDimensions() {}

    public static final float WIDTH  = 0.6f;
    public static final float DEPTH  = 0.6f;
    public static final float HEIGHT = 1.8f;
    public static final float CROUCH_HEIGHT = 1.0f;
    public static final float EYE_HEIGHT = 1.62f;
    /** Uniform player scale: a 2.0-tall model hitbox becomes 1.7, so a 2-block gap is passable. */
    public static final float SCALE = 0.85f;
}
