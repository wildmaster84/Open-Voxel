package net.openvoxel.engine.physics;

import net.openvoxel.engine.entity.PlayerEntity;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.rendering.Camera;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;
import net.openvoxel.engine.world.block.Block;

public class PhysicsEngine {
    private final World world;
    private final Camera camera;
    private final PlayerEntity player;

    private static final double CROUCH_HEIGHT = PlayerDimensions.CROUCH_HEIGHT;
    private static final double EYE_HEIGHT = PlayerDimensions.EYE_HEIGHT;

    private boolean isOnGround = false;
    private boolean crouching = false;
    private boolean jumpedThisTick = false;

    private static final double JUMP_VELOCITY = 8;

    private static final double STEP_HEIGHT = 0.5;

    public PhysicsEngine(World world, Camera camera, PlayerEntity player) {
        this.world = world;
        this.camera = camera;
        this.player = player;
        player.stepHeight = STEP_HEIGHT;
        player.autoIntegrate = false;
    }

    private boolean allowStepUp() {
        return isOnGround && !jumpedThisTick && player.velocity.y <= 1e-4;
    }

    public boolean isOnGround() { return isOnGround; }

    public void resetFall() {
        player.velocity.y = 0;
        isOnGround = false;
    }

    public void tick(float delta, boolean jumpPressed, boolean crouchPressed) {
        crouching = crouchPressed;
        player.height = crouching ? Math.min(player.standHeight, CROUCH_HEIGHT) : player.standHeight;

        if (!isPlayerChunkLoaded()) {
            player.velocity.y = 0;
            isOnGround = false;
            return;
        }

        Submersion sub = computeSubmersion(player.position);
        boolean inWater = sub.ratio > 0f;
        lastSubmersion = sub;

        if (!inWater) {
            player.swimUp = false;
            if (jumpPressed && isOnGround) {
                player.velocity.y = JUMP_VELOCITY;
                isOnGround = false;
                jumpedThisTick = true;
            } else {
                jumpedThisTick = false;
            }
        } else {
            player.swimUp = jumpPressed;
            jumpedThisTick = jumpPressed;
        }

        Vector3d pos = player.position;
        Collision.depenetrate(world, pos, player.width, player.depth,
                player.height, player.hitboxOffsetY, player);
        player.integrate(world, delta);
        isOnGround = player.landed;

        if (inWater && world.liquidFlowAt(pos.x, pos.y, pos.z, flowScratch)) {
            if (flowScratch.x != 0 || flowScratch.z != 0) {
                moveHorizontal(flowScratch.x * delta, flowScratch.z * delta, player.height);
            }
        }

        camera.getPosition().set(pos);
    }

    private final Vector3d flowScratch = new Vector3d();

    private boolean isPlayerChunkLoaded() {
        Vector3d pos = player.position;
        Chunk chunk = world.getChunkIfLoaded(
                Math.floorDiv((int) Math.floor(pos.x), Chunk.SIZE),
                Math.floorDiv((int) Math.floor(pos.z), Chunk.SIZE));

        return chunk != null && chunk.isFilled();
    }

    public void moveHorizontal(double dx, double dz, double playerHeight) {
        if (!isPlayerChunkLoaded()) return;

        Vector3d pos = player.position;
        Collision.depenetrate(world, pos, player.width, player.depth,
                playerHeight, player.hitboxOffsetY, player);
        Collision.moveHorizontal(world, pos, player.width, player.depth, playerHeight,
                player.hitboxOffsetY, STEP_HEIGHT, dx, dz, allowStepUp(), player);
    }

    public List<String> debugOverlaps(float height) {
        Vector3d pos = player.position;
        AABB box = Collision.box(pos.x, pos.y + player.hitboxOffsetY, pos.z,
                player.width, player.depth, height);
        List<String> hits = new ArrayList<>();
        for (AABB c : Collision.nearbyColliders(world, box, 0, 0, 0, player)) {
            if (!c.overlaps(box)) continue;
            double ox = Math.min(box.maxX, c.maxX) - Math.max(box.minX, c.minX);
            double oy = Math.min(box.maxY, c.maxY) - Math.max(box.minY, c.minY);
            double oz = Math.min(box.maxZ, c.maxZ) - Math.max(box.minZ, c.minZ);
            if (Math.min(ox, Math.min(oy, oz)) <= AABB.FACE_EPS) continue;
            hits.add(String.format("%d %d %d",
                    (int) Math.floor(c.minX), (int) Math.floor(c.minY), (int) Math.floor(c.minZ)));
        }
        return hits;
    }

    private static final class Submersion {
        boolean feet, torso, head;
        float ratio;
        Block liquid;
    }

    private Submersion computeSubmersion(Vector3d pos) {
        int gx = (int) Math.floor(pos.x);
        int gz = (int) Math.floor(pos.z);
        int yFeet  = (int) Math.floor(pos.y);
        int yTorso = (int) Math.floor(pos.y + EYE_HEIGHT * 0.5f);
        int yHead  = (int) Math.floor(pos.y + EYE_HEIGHT);
        Submersion s = new Submersion();
        s.feet  = liquidAt(gx, yFeet,  gz, s);
        s.torso = liquidAt(gx, yTorso, gz, s);
        s.head  = liquidAt(gx, yHead,  gz, s);
        int count = (s.feet ? 1 : 0) + (s.torso ? 1 : 0) + (s.head ? 1 : 0);
        s.ratio = count / 3.0f;
        return s;
    }

    private boolean liquidAt(int x, int y, int z, Submersion s) {
        long state = world.getState(x, y, z);
        Block t = BlockRegistry.byId(BlockState.typeId(state));
        if (t.isLiquid()) {
            if (s.liquid == null) s.liquid = t;
            return true;
        }
        return false;
    }

    private Submersion lastSubmersion;

    public Block getSubmergedLiquid() {
        return lastSubmersion != null ? lastSubmersion.liquid : null;
    }
}
