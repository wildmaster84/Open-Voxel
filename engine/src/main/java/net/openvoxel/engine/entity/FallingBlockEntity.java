package net.openvoxel.engine.entity;

import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.world.World;

/**
 * A block in free-fall. Server-side: created by FallingBlockSimulator,
 * ticked by the sim thread with gravity, lands and converts back to a
 * world block. Client-side: spawned by ENTITY_SPAWN, animated with the
 * same gravity, removed by ENTITY_REMOVE + BLOCK_UPDATE.
 *
 * The wire carries spawn (start pos + velocity + state), mid-flight
 * velocity changes (ENTITY_VELOCITY — thrown entities), and land (final
 * pos). Clients integrate the identical deterministic trajectory locally:
 * constant horizontal velocity, gravity on Y. No per-tick move packets.
 */
public class FallingBlockEntity extends Entity {
    /** The block state being carried (what to place on landing). */
    public final long blockState;
    /** MC-like gravity for falling blocks. */
    private static final double GRAVITY = 26.0; // blocks/s^2
    /** Terminal velocity cap so long falls don't get absurd. */
    private static final double MAX_FALL_SPEED = 40.0;

    public FallingBlockEntity(long blockState) {
        super(EntityType.FALLING_BLOCK, 0); // carries nothing but its block state
        this.blockState = blockState;
        this.floatOnWater = false; // sand/gravel sink through liquid
    }

    /** Client-side: predict position after `elapsed` seconds of fall.
     *  Matches the server-side gravity integration. */
    public double predictedY(double elapsed) {
        double t = elapsed;
        double v = GRAVITY * t;
        if (v > MAX_FALL_SPEED) {
            double cappedT = MAX_FALL_SPEED / GRAVITY;
            return position.y
                    - 0.5 * GRAVITY * cappedT * cappedT
                    - MAX_FALL_SPEED * (t - cappedT);
        }
        return position.y - 0.5 * GRAVITY * t * t;
    }

    /** Total fall time in seconds for a given drop distance. */
    public static double fallTime(double distance) {
        // t = sqrt(2d/g), clamped by terminal velocity
        double t = Math.sqrt(2.0 * distance / GRAVITY);
        double v = GRAVITY * t;
        if (v > MAX_FALL_SPEED) {
            double cappedDist = 0.5 * GRAVITY * (MAX_FALL_SPEED / GRAVITY) * (MAX_FALL_SPEED / GRAVITY);
            return MAX_FALL_SPEED / GRAVITY + (distance - cappedDist) / MAX_FALL_SPEED;
        }
        return t;
    }

    /** Server-side tick: integrate velocity + gravity, check landing.
     *  Horizontal velocity is constant (no drag) so client prediction
     *  matches exactly. */
    @Override
    public void tick() {
        if (landed) return;
        final double dt = 1.0 / VoxelEngine.WORLD_TICK_RATE; // integrate at the world tick rate
        velocity.y -= GRAVITY * dt;
        if (velocity.y < -MAX_FALL_SPEED) velocity.y = -MAX_FALL_SPEED;
        position.x += velocity.x * dt;
        position.y += velocity.y * dt;
        position.z += velocity.z * dt;
        // Landing check is done by the server sim (it owns the world),
        // not here — keeps this class usable headlessly.
    }

    public static double getGravity() { return GRAVITY; }
    public static double getMaxFallSpeed() { return MAX_FALL_SPEED; }

    /** Falling blocks run their own integration in {@link #tick()} (the server
     *  sim owns their landing), so the shared step is a no-op here. */
    @Override
    public void integrate(World world, double dt) { }
}
