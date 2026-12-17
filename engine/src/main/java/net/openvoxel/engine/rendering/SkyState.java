package net.openvoxel.engine.rendering;

import net.openvoxel.engine.net.Protocol;

public final class SkyState {
    private static final long START_TICKS = 2000;

    private static volatile long serverTicks = START_TICKS;
    private static volatile long syncNanos = System.nanoTime();
    private static float localTicks = START_TICKS;
    private static volatile float cloudTarget = 0f;
    private static float cloudCover = 0f;

    private SkyState() {}

    public static void sync(long ticks) {
        if (ticks >= 0) serverTicks = ticks;
        syncNanos = System.nanoTime();
    }

    public static void setClouds(int u8) {
        float t = (u8 & 0xFF) / 255f;
        if (t < 0f) t = 0f;
        if (t > 1f) t = 1f;
        cloudTarget = t;
    }

    public static void reset() {
        serverTicks = START_TICKS;
        localTicks = START_TICKS;
        syncNanos = System.nanoTime();
        cloudTarget = 0f;
        cloudCover = 0f;
    }

    public static void tick(float dt) {
        localTicks += dt * 20f;
        float target = serverTicks + (System.nanoTime() - syncNanos) / 50_000_000f;
        float diff = target - localTicks;
        if (diff > 600f || diff < -600f) {
            localTicks = target;
        } else {
            localTicks += Math.signum(diff) * Math.min(Math.abs(diff), dt * 60f);
        }

        cloudCover += (cloudTarget - cloudCover) * Math.min(1f, dt * 0.6f);
    }

    public static float timeOfDay01() {
        float t = (localTicks % Protocol.DAY_TICKS) / (float) Protocol.DAY_TICKS;
        return t < 0f ? t + 1f : t;
    }

    public static float cloudCover() { return cloudCover; }

    public static long ticks() { return (long) localTicks; }

    public static long serverTicks() { return serverTicks; }
}
