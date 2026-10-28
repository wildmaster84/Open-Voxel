package net.openvoxel.engine.rendering;

import net.openvoxel.engine.net.Protocol;

/**
 * Client-side world sky state: the server's clock (TIME packet) and cloud
 * cover (CLOUDS packet). The server owns both; between pushes the client
 * advances the clock locally at 20 tps and eases cloud cover toward the
 * last pushed target, so the sky moves smoothly at zero traffic cost.
 *
 * Render thread calls tick(dt) every frame; the net thread calls sync() /
 * setClouds() on packet arrival (fields are volatile where they cross).
 * With no server (main menu) the clock free-runs from morning.
 */
public final class SkyState {

    /** Morning on day 0 — a world always starts in daylight. */
    private static final long START_TICKS = 2000;

    private static volatile long serverTicks = START_TICKS;
    /** When the last TIME push arrived — the pushed value was true at that
     *  moment and has been aging forward at 20 tps ever since. */
    private static volatile long syncNanos = System.nanoTime();
    private static float localTicks = START_TICKS;      // render thread only
    private static volatile float cloudTarget = 0f;
    private static float cloudCover = 0f;               // render thread only

    private SkyState() {}

    /** TIME packet arrived (net thread). */
    public static void sync(long ticks) {
        if (ticks >= 0) serverTicks = ticks;
        syncNanos = System.nanoTime();
    }

    /** CLOUDS packet arrived (net thread). u8 0..255. */
    public static void setClouds(int u8) {
        float t = (u8 & 0xFF) / 255f;
        if (t < 0f) t = 0f;
        if (t > 1f) t = 1f;
        cloudTarget = t;
    }

    /** Fresh connection: don't carry the last server's sky over. */
    public static void reset() {
        serverTicks = START_TICKS;
        localTicks = START_TICKS;
        syncNanos = System.nanoTime();
        cloudTarget = 0f;
        cloudCover = 0f;
    }

    /** Render thread, every frame: advance the clock, ease the clouds. */
    public static void tick(float dt) {
        localTicks += dt * 20f;
        // Resync against the EXTRAPOLATED server clock, not the stale
        // snapshot: the pushed value was true when it ARRIVED and keeps
        // aging forward at 20 tps between pushes. Correcting toward the
        // frozen snapshot instead cancels the natural advance (the push
        // is always a little behind), freezing the sun between pushes and
        // bursting it forward on each one — rise, stop, repeat.
        float target = serverTicks + (System.nanoTime() - syncNanos) / 50_000_000f;
        float diff = target - localTicks;
        if (diff > 600f || diff < -600f) {
            localTicks = target;
        } else {
            localTicks += Math.signum(diff) * Math.min(Math.abs(diff), dt * 60f);
        }

        cloudCover += (cloudTarget - cloudCover) * Math.min(1f, dt * 0.6f);
    }

    /** Time of day 0..1: 0 sunrise, 0.25 noon, 0.5 sunset, 0.75 midnight. */
    public static float timeOfDay01() {
        float t = (localTicks % Protocol.DAY_TICKS) / (float) Protocol.DAY_TICKS;
        return t < 0f ? t + 1f : t;
    }

    /** Current cloud cover 0..1 (eased toward the server's target). */
    public static float cloudCover() { return cloudCover; }

    /** Absolute world ticks (for cloud drift anchoring etc.). */
    public static long ticks() { return (long) localTicks; }

    /** The last pushed server clock value (diagnostics). */
    public static long serverTicks() { return serverTicks; }
}
