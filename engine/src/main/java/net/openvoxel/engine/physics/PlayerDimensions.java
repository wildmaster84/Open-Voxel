package net.openvoxel.engine.physics;

/** Single source of truth for the player collision box. InputHandler
 *  (placement checks) and PhysicsEngine (movement) must agree — duplicating
 *  these constants made them drift before. */
public final class PlayerDimensions {
    private PlayerDimensions() {}

    public static final float WIDTH  = 0.6f;
    public static final float DEPTH  = 0.6f;
    public static final float HEIGHT = 1.8f;
    public static final float CROUCH_HEIGHT = 1.0f;
    public static final float EYE_HEIGHT = 1.62f;
}
