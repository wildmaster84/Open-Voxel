package engine.entity;

import org.joml.Vector3f;

/**
 * A block in free-fall. Server-side: created by FallingBlockSimulator,
 * ticked by the sim thread with gravity, lands and converts back to a
 * world block. Client-side: spawned by ENTITY_SPAWN, animated with the
 * same gravity, removed by ENTITY_REMOVE + BLOCK_UPDATE.
 *
 * The wire only carries spawn (start pos + state) and land (final pos) —
 * the client integrates the trajectory locally. No per-tick move packets.
 */
public class FallingBlockEntity extends Entity {
    /** The block state being carried (what to place on landing). */
    public final long blockState;
    /** Velocity (blocks/sec). Starts at 0, gravity accelerates. */
    public final Vector3f velocity = new Vector3f();
    /** True once the entity has landed and should be converted to a block. */
    public boolean landed;

    /** MC-like gravity for falling blocks. */
    private static final float GRAVITY = 26.0f; // blocks/s^2
    /** Terminal velocity cap so long falls don't get absurd. */
    private static final float MAX_FALL_SPEED = 40f;

    public FallingBlockEntity(long blockState) {
        super(EntityType.FALLING_BLOCK);
        this.blockState = blockState;
    }

    /** Client-side: predict position after `elapsed` seconds of fall.
     *  Matches the server-side gravity integration. */
    public float predictedY(float elapsed) {
        float t = elapsed;
        float v = GRAVITY * t;
        if (v > MAX_FALL_SPEED) {
            float cappedT = MAX_FALL_SPEED / GRAVITY;
            return position.y
                    - 0.5f * GRAVITY * cappedT * cappedT
                    - MAX_FALL_SPEED * (t - cappedT);
        }
        return position.y - 0.5f * GRAVITY * t * t;
    }

    /** Total fall time in seconds for a given drop distance. */
    public static float fallTime(float distance) {
        // t = sqrt(2d/g), clamped by terminal velocity
        float t = (float) Math.sqrt(2.0 * distance / GRAVITY);
        float v = GRAVITY * t;
        if (v > MAX_FALL_SPEED) {
            float cappedDist = 0.5f * GRAVITY * (MAX_FALL_SPEED / GRAVITY) * (MAX_FALL_SPEED / GRAVITY);
            return MAX_FALL_SPEED / GRAVITY + (distance - cappedDist) / MAX_FALL_SPEED;
        }
        return t;
    }

    /** Server-side tick: integrate gravity, check landing. */
    @Override
    public void tick() {
        if (landed) return;
        velocity.y -= GRAVITY * (1f / 20f); // sim ticks at 20 Hz
        if (velocity.y < -MAX_FALL_SPEED) velocity.y = -MAX_FALL_SPEED;
        position.y += velocity.y * (1f / 20f);
        // Landing check is done by the server sim (it owns the world),
        // not here — keeps this class usable headlessly.
    }

    public static float getGravity() { return GRAVITY; }
    public static float getMaxFallSpeed() { return MAX_FALL_SPEED; }
}
