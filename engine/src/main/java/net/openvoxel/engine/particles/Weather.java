package net.openvoxel.engine.particles;

import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.world.World;

import java.util.Random;

/**
 * Client-side ambient weather rendering. The SERVER owns the weather —
 * the cycle, and the form (rain vs snow) picked from each player's local
 * biome — and pushes it via the WEATHER packet. This class only turns the
 * current state into a particle column around the camera: zero
 * per-particle network traffic, and every player sees the weather for
 * the biome they're standing in.
 */
public final class Weather {
    /** The server's last pushed weather for this player. */
    private static volatile int state = Protocol.WEATHER_CLEAR;

    private static final Random rand = new Random();

    /** Spawn disc: radius, and height above the camera. Kept tight so
     *  the column stays dense — rain reads by how much is on screen at
     *  once, not how big the storm area is. */
    private static final float RADIUS = 18f;
    private static final float HEIGHT = 10f;
    /** Particles per second while active. */
    private static final float RAIN_RATE = 450f;
    private static final float SNOW_RATE = 90f;
    /** Sky gate: columns darker than this at the camera's level are
     *  considered covered — no precipitation spawns there, so it doesn't
     *  rain indoors. Sampled per particle: the disc spans ~50 columns. */
    private static final float SKY_GATE = 0.35f;

    private Weather() {}

    public static int get() { return state; }

    public static void set(int weather) {
        if (weather == Protocol.WEATHER_CLEAR
                || weather == Protocol.WEATHER_RAIN
                || weather == Protocol.WEATHER_SNOW) {
            state = weather;
        }
    }

    /** Per-frame ambient emission around the camera (render thread,
     *  next to ParticleEngine.tick). */
    public static void emitAround(Camera cam, World world, float dayFactor, float dt) {
        int w = state;
        if (w == Protocol.WEATHER_CLEAR || dt <= 0) return;
        float expected = (w == Protocol.WEATHER_SNOW ? SNOW_RATE : RAIN_RATE) * dt;
        int n = (int) expected + (rand.nextFloat() < expected - (int) expected ? 1 : 0);
        if (n <= 0) return;
        net.openvoxel.engine.light.LightEngine le =
                net.openvoxel.engine.VoxelEngine.getLightEngine();
        double cx = cam.getPosition().x, cy = cam.getPosition().y, cz = cam.getPosition().z;
        String style = w == Protocol.WEATHER_SNOW ? "snow" : "rain";
        for (int k = 0; k < n; k++) {
            double ang = rand.nextDouble() * Math.PI * 2;
            double r = Math.sqrt(rand.nextDouble()) * RADIUS;
            double x = cx + Math.cos(ang) * r;
            double z = cz + Math.sin(ang) * r;
            double y = cy + HEIGHT;
            if (le != null && world != null
                    && le.sampleSkyLight01(world, (int) Math.floor(x),
                            (int) Math.floor(cy + 2), (int) Math.floor(z), dayFactor)
                    < SKY_GATE) {
                continue; // roofed column: stays dry
            }
            ParticleEngine.spawnAt(style, x, y, z, -1);
        }
    }
}
