package net.openvoxel.engine.particles;

import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;

import java.util.Random;
import net.openvoxel.engine.world.block.Block;

public final class BlockAmbience {
    private static final Random rand = new Random();
    private static final int RADIUS = 10;
    private static final int UP = 6, DOWN = 4;
    private static final float EMBER_RATE = 4f;
    private static final float RESCAN = 0.4f;
    private static final int MAX_FIRE = 256;

    private static final int[] fx = new int[MAX_FIRE];
    private static final int[] fy = new int[MAX_FIRE];
    private static final int[] fz = new int[MAX_FIRE];
    private static int fireCount;
    private static float rescanTimer;
    private static float carry;

    private BlockAmbience() {}

    public static void emitAround(Camera cam, World world, float dt) {
        if (world == null || dt <= 0) return;
        rescanTimer -= dt;
        if (rescanTimer <= 0f) {
            rescanTimer = RESCAN;
            rescan(cam, world);
        }
        if (fireCount == 0) { carry = 0f; return; }
        carry += fireCount * EMBER_RATE * dt;
        int n = (int) carry;
        carry -= n;
        for (int k = 0; k < n; k++) {
            int i = rand.nextInt(fireCount);
            double x = fx[i] + 0.15 + rand.nextDouble() * 0.7;
            double y = fy[i] + 0.25 + rand.nextDouble() * 0.75;
            double z = fz[i] + 0.15 + rand.nextDouble() * 0.7;
            ParticleEngine.spawnAt("ember", x, y, z, -1);
        }
    }

    private static void rescan(Camera cam, World world) {
        fireCount = 0;
        int cx = (int) Math.floor(cam.getPosition().x);
        int cy = (int) Math.floor(cam.getPosition().y);
        int cz = (int) Math.floor(cam.getPosition().z);
        int fireId = BlockRegistry.FIRE.getId();
        for (int y = cy - DOWN; y <= cy + UP; y++) {
            for (int z = cz - RADIUS; z <= cz + RADIUS; z++) {
                for (int x = cx - RADIUS; x <= cx + RADIUS; x++) {
                    if (BlockState.typeId(world.getState(x, y, z)) != fireId) continue;
                    if (fireCount >= MAX_FIRE) return;
                    fx[fireCount] = x;
                    fy[fireCount] = y;
                    fz[fireCount] = z;
                    fireCount++;
                }
            }
        }
    }
}
