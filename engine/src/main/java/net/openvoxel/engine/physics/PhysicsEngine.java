package net.openvoxel.engine.physics;

import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;
import net.openvoxel.engine.world.block.LiquidProperties;
import net.openvoxel.engine.rendering.Camera;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;

/**
 * Player movement and collision.
 *
 * Design: swept AABB against voxel colliders, axis-sequential (X, then Z,
 * then Y via {@link #tick}), with a depenetration pass before every move.
 *
 * Why depenetration: the swept guards below (classic MC semantics) only
 * clamp movement against colliders the player does NOT already overlap.
 * That is deliberate - it means being inside a block never traps you
 * (spawning in terrain, a block placed into you, crouch-stand under a
 * ledge). But it also means any pre-existing overlap is a tunneling hole:
 * float drift from {@code pos += allowed} can land the box 1 ULP inside a
 * face, the guard then skips that collider, and the player slides through
 * the whole block. Depenetration clears that overlap the same tick, before
 * the swept pass, so the guards always see a clean box and penetration can
 * never deepen.
 */
public class PhysicsEngine {
    private final World world;
    private final Camera camera;

    private static final double PLAYER_WIDTH = PlayerDimensions.WIDTH;
    private static final double PLAYER_DEPTH = PlayerDimensions.DEPTH;
    private static final double PLAYER_HEIGHT = PlayerDimensions.HEIGHT;
    private static final double CROUCH_HEIGHT = PlayerDimensions.CROUCH_HEIGHT;
    private static final double EYE_HEIGHT = PlayerDimensions.EYE_HEIGHT;

    private double velocityY = 0;
    private boolean isOnGround = false;
    private boolean crouching = false;
    private boolean jumpedThisTick = false;

    private static final double GRAVITY = -25;
    private static final double JUMP_VELOCITY = 8;

    // Liquid physics constants moved to LiquidProperties (per-liquid:
    // water is swimmy, lava is slow and thick, future liquids set their own).

    private static final double STEP_HEIGHT = 0.5;

    // No world border: positions are f64 end-to-end (protocol v7), so the
    // world is effectively infinite. The only hard ceiling is int block
    // coords (±2^31 blocks); the server clamps to a sanity band below that.

    public PhysicsEngine(World world, Camera camera) {
        this.world = world;
        this.camera = camera;
    }

    private boolean allowStepUp() {
        return isOnGround && !jumpedThisTick && velocityY <= 1e-4;
    }

    /** True while the player rests on a solid surface (animation airborne flag). */
    public boolean isOnGround() { return isOnGround; }

    /** Server force-position (SPAWN packet): cancel vertical momentum so a
     *  mid-fall teleport doesn't carry the fall to the destination. */
    public void resetFall() {
        velocityY = 0;
        isOnGround = false;
    }

    // ------------------------------------------------------------------
    // Vertical: gravity / swimming + Y sweep. Called once per game tick.
    // ------------------------------------------------------------------
    public void tick(float delta, boolean jumpPressed, boolean crouchPressed) {
        crouching = crouchPressed;
        final double playerHeight = crouching ? CROUCH_HEIGHT : PLAYER_HEIGHT;

        // Spawn guard: if the chunk under the player isn't loaded yet, freeze
        // physics entirely. Unloaded chunks read as AIR, so gravity would
        // otherwise accelerate the player through the world while generation
        // catches up (classic join/spawn fall-through).
        if (!isPlayerChunkLoaded()) {
            velocityY = 0;
            isOnGround = false;
            return;
        }

        Submersion sub = computeSubmersion(camera.getPosition());
        boolean inWater = sub.ratio > 0f;
        lastSubmersion = sub;

        if (!inWater) {
            if (jumpPressed && isOnGround) {
                velocityY = JUMP_VELOCITY;
                isOnGround = false;
                jumpedThisTick = true;
            } else {
                jumpedThisTick = false;
            }
            velocityY += GRAVITY * delta;
        } else {
            LiquidProperties props = sub.liquid != null
                ? LiquidProperties.of(sub.liquid.getId()) : LiquidProperties.DEFAULT;
            jumpedThisTick = jumpPressed;
            if (jumpPressed) {
                velocityY += props.swimUpAccel * delta;
            } else {
                velocityY += props.gravity * delta;
            }
            if (velocityY > props.vyUpMax) velocityY = props.vyUpMax;
            if (velocityY < props.vyDownMax) velocityY = props.vyDownMax;
        }

        Vector3d pos = camera.getPosition();
        depenetrate(pos, playerHeight);
        AABB player = playerAABB(pos.x, pos.y, pos.z, playerHeight);

        double dy = velocityY * delta;
        List<AABB> colliders = collectNearbyColliders(player, 0, dy, 0);
        double resolvedDy = collideY(player, colliders, dy);

        if (resolvedDy != dy) {
            if (dy < 0) isOnGround = true;
            velocityY = 0;
        } else {
            isOnGround = false;
        }

        player = player.offset(0, resolvedDy, 0);
        pos.y = player.minY;
    }

    /** True when the chunk containing the player's feet is loaded. */
    private boolean isPlayerChunkLoaded() {
        Vector3d pos = camera.getPosition();
        Chunk chunk = world.getChunkIfLoaded(
                Math.floorDiv((int) Math.floor(pos.x), Chunk.SIZE),
                Math.floorDiv((int) Math.floor(pos.z), Chunk.SIZE));
        // Network worlds create placeholder air chunks on access; only a
        // filled chunk counts as loaded ground.
        return chunk != null && chunk.isFilled();
    }

    // ------------------------------------------------------------------
    // Horizontal: depenetrate, swept X then Z, auto step-up.
    // Mutates the camera position. Called once per game tick.
    // ------------------------------------------------------------------
    public void moveHorizontal(double dx, double dz, double playerHeight) {
        // Same spawn guard as tick(): never move into/over unloaded space.
        if (!isPlayerChunkLoaded()) return;

        Vector3d pos = camera.getPosition();
        depenetrate(pos, playerHeight);

        AABB box = playerAABB(pos.x, pos.y, pos.z, playerHeight);
        double appliedX = 0, appliedZ = 0;

        if (dx != 0) {
            appliedX = collideX(box, collectNearbyColliders(box, dx, 0, 0), dx);
            box = box.offset(appliedX, 0, 0);
            pos.x += appliedX;
        }
        if (dz != 0) {
            appliedZ = collideZ(box, collectNearbyColliders(box, 0, 0, dz), dz);
            box = box.offset(0, 0, appliedZ);
            pos.z += appliedZ;
        }

        boolean blocked = (dx != 0 && Math.abs(appliedX - dx) > 1e-6)
                       || (dz != 0 && Math.abs(appliedZ - dz) > 1e-6);
        if (blocked && allowStepUp()) {
            tryStepUp(pos, dx, dz, appliedX, appliedZ, playerHeight);
        }
    }

    /** Push the player out of genuine penetration.
     *
     *  Per pass, resolve only the DEEPEST-overlapping collider, along its
     *  least-overlap axis, by the true minimum translation distance
     *  (min(c.max - box.min, box.max - c.min) - the raw overlap depth is NOT
     *  the ejection distance for an embedded box). Resolving one collider at
     *  a time with re-evaluation handles walls; drift-scale flush contact
     *  (<= FACE_EPS) is left to the EPS-tolerant swept guards.
     *
     *  A box wedged across the shared face of two adjacent blocks has no
     *  per-collider fixpoint (each block's MTV points into the other), so
     *  after a few passes we give up on lateral ejection and pop the player
     *  UP above the highest overlapping collider - which is exactly the
     *  "spawned in terrain -> stand on top of it" behavior. */
    private void depenetrate(Vector3d pos, double height) {
        for (int pass = 0; pass < 6; pass++) {
            AABB box = playerAABB(pos.x, pos.y, pos.z, height);
            AABB best = null;
            double bestDepth = 0;
            int bestAxis = 0;
            for (AABB c : collectNearbyColliders(box, 0, 0, 0)) {
                if (!c.overlaps(box)) continue;
                double ox = Math.min(box.maxX, c.maxX) - Math.max(box.minX, c.minX);
                double oy = Math.min(box.maxY, c.maxY) - Math.max(box.minY, c.minY);
                double oz = Math.min(box.maxZ, c.maxZ) - Math.max(box.minZ, c.minZ);
                double depth = Math.min(ox, Math.min(oy, oz));
                if (depth > bestDepth) {
                    bestDepth = depth;
                    best = c;
                    bestAxis = depth == ox ? 0 : (depth == oy ? 1 : 2);
                }
            }
            if (best == null) return;            // clean
            if (bestDepth <= AABB.FACE_EPS) return; // drift: swept guard holds

            double push;
            if (bestAxis == 0) {
                push = Math.min(best.maxX - box.minX, box.maxX - best.minX);
                pos.x += (box.minX + box.maxX) < (best.minX + best.maxX) ? -push : push;
            } else if (bestAxis == 1) {
                push = Math.min(best.maxY - box.minY, box.maxY - best.minY);
                pos.y += (box.minY + box.maxY) < (best.minY + best.maxY) ? -push : push;
            } else {
                push = Math.min(best.maxZ - box.minZ, box.maxZ - best.minZ);
                pos.z += (box.minZ + box.maxZ) < (best.minZ + best.maxZ) ? -push : push;
            }
        }

        // No lateral fixpoint (wedged across a shared face): stand on top.
        AABB box = playerAABB(pos.x, pos.y, pos.z, height);
        double top = Double.NEGATIVE_INFINITY;
        for (AABB c : collectNearbyColliders(box, 0, 0, 0)) {
            if (c.overlaps(box)) top = Math.max(top, c.maxY);
        }
        if (top > Double.NEGATIVE_INFINITY) pos.y = top;
    }

    /** Auto step-up: from the pre-move position, raise by STEP_HEIGHT, redo
     *  the horizontal move, then drop back down. Accepted only when it makes
     *  strictly more horizontal progress AND the landing box is overlap-free. */
    private void tryStepUp(Vector3d pos, double dx, double dz,
                           double appliedX, double appliedZ, double height) {
        double baseX = pos.x - appliedX, baseY = pos.y, baseZ = pos.z - appliedZ;
        AABB raised = playerAABB(baseX, baseY + STEP_HEIGHT, baseZ, height);
        if (overlapsAny(raised)) return;

        double rx = dx, rz = dz;
        if (dx != 0) rx = collideX(raised, collectNearbyColliders(raised, dx, 0, 0), dx);
        AABB r2 = raised.offset(rx, 0, 0);
        if (dz != 0) rz = collideZ(r2, collectNearbyColliders(r2, 0, 0, dz), dz);
        r2 = r2.offset(0, 0, rz);

        double gained = Math.hypot(rx - appliedX, rz - appliedZ);
        if (gained < 1e-4) return;

        double drop = collideY(r2, collectNearbyColliders(r2, 0, -STEP_HEIGHT, 0), -STEP_HEIGHT);
        if (drop <= -STEP_HEIGHT + 1e-6) return; // fell the full height: nothing to land on
        AABB landing = r2.offset(0, drop, 0);
        if (overlapsAny(landing)) return;

        pos.x = landing.minX + PLAYER_WIDTH * 0.5;
        pos.y = landing.minY;
        pos.z = landing.minZ + PLAYER_DEPTH * 0.5;
    }

    private boolean overlapsAny(AABB box) {
        for (AABB c : collectNearbyColliders(box, 0, 0, 0)) {
            if (c.overlaps(box)) return true;
        }
        return false;
    }

    /** Debug: block coords of every collider the player genuinely overlaps
     *  (deeper than FACE_EPS - drift-scale flush contact is normal and is
     *  held by the swept guards, so it is not reported). */
    public List<String> debugOverlaps(float height) {
        Vector3d pos = camera.getPosition();
        AABB box = playerAABB(pos.x, pos.y, pos.z, height);
        List<String> hits = new ArrayList<>();
        for (AABB c : collectNearbyColliders(box, 0, 0, 0)) {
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

    private AABB playerAABB(double x, double y, double z, double height) {
        double halfW = PLAYER_WIDTH * 0.5;
        double halfD = PLAYER_DEPTH * 0.5;
        return new AABB(x - halfW, y, z - halfD, x + halfW, y + height, z + halfD);
    }

    private List<AABB> collectNearbyColliders(AABB player, double dx, double dy, double dz) {
        final double PAD = 0.001;
        double minX = Math.min(player.minX, player.minX + dx) - PAD;
        double minY = Math.min(player.minY, player.minY + dy) - PAD;
        double minZ = Math.min(player.minZ, player.minZ + dz) - PAD;
        double maxX = Math.max(player.maxX, player.maxX + dx) + PAD;
        double maxY = Math.max(player.maxY, player.maxY + dy) + PAD;
        double maxZ = Math.max(player.maxZ, player.maxZ + dz) + PAD;

        // Long math + span clamp. At |coord| >= 2^31 the (int) cast saturates
        // (3e9 -> Integer.MAX_VALUE); x1 == MAX_VALUE then wraps x++ back to
        // MIN_VALUE and the loop never terminates — that was the far-from-
        // spawn hardlock (render thread pegged in this scan). NaN floors to 0.
        final long MAX_SCAN = 64;
        long lx0 = (long) Math.floor(minX), lx1 = (long) Math.floor(maxX);
        long ly0 = (long) Math.floor(minY), ly1 = (long) Math.floor(maxY);
        long lz0 = (long) Math.floor(minZ), lz1 = (long) Math.floor(maxZ);
        if (lx1 - lx0 > MAX_SCAN) { long c = (lx0 + lx1) / 2; lx0 = c - MAX_SCAN / 2; lx1 = c + MAX_SCAN / 2; }
        if (ly1 - ly0 > MAX_SCAN) { long c = (ly0 + ly1) / 2; ly0 = c - MAX_SCAN / 2; ly1 = c + MAX_SCAN / 2; }
        if (lz1 - lz0 > MAX_SCAN) { long c = (lz0 + lz1) / 2; lz0 = c - MAX_SCAN / 2; lz1 = c + MAX_SCAN / 2; }
        // Long loop counters: even span-clamped bounds can sit AT the int
        // limit (pos = 2^31), where an int counter would wrap mid-loop.
        ArrayList<AABB> out = new ArrayList<>();
        for (long y = ly0; y <= ly1; y++) {
            if (y < 0 || y >= Chunk.HEIGHT) continue;
            for (long z = lz0; z <= lz1; z++) {
                for (long x = lx0; x <= lx1; x++) {
                    long state = getStateAt(world, (int) x, (int) y, (int) z);
                    if (state == 0) continue;

                    BlockType type = BlockType.fromId(BlockState.typeId(state));
                    if (!type.isSolid()) continue;

                    getCollisionBoxesForState(world, state, out, (int) x, (int) y, (int) z);
                }
            }
        }
        return out;
    }

    private static void getCollisionBoxesForState(World world, long state, List<AABB> out, int bx, int by, int bz) {
        BlockType type = BlockType.fromId(BlockState.typeId(state));
        if (type.getShape() == net.openvoxel.engine.world.block.BlockShape.STAIRS) {
            // Corner stairs resolve their shape from neighbors, so collision
            // must match the meshed L / quarter — not the straight-stair pair.
            for (AABB local : net.openvoxel.engine.world.block.StairCorners.collisionBoxes(world, bx, by, bz, state)) {
                out.add(local.offset(bx, by, bz));
            }
            return;
        }
        for (AABB local : type.getShape().collisionBoxes(state)) {
            out.add(local.offset(bx, by, bz));
        }
    }

    private double collideX(AABB player, List<AABB> colliders, double dx) {
        double out = dx;
        for (AABB c : colliders) out = c.collideX(player, out);
        return out;
    }
    private double collideY(AABB player, List<AABB> colliders, double dy) {
        double out = dy;
        for (AABB c : colliders) out = c.collideY(player, out);
        return out;
    }
    private double collideZ(AABB player, List<AABB> colliders, double dz) {
        double out = dz;
        for (AABB c : colliders) out = c.collideZ(player, out);
        return out;
    }

    private static final class Submersion {
        boolean feet, torso, head;
        float ratio;
        /** Which liquid the player is in (null when dry). */
        BlockType liquid;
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

    /** Liquid test that also records which liquid (first one wins). */
    private boolean liquidAt(int x, int y, int z, Submersion s) {
        long state = getStateAt(world, x, y, z);
        BlockType t = BlockType.fromId(BlockState.typeId(state));
        if (t.isLiquid()) {
            if (s.liquid == null) s.liquid = t;
            return true;
        }
        return false;
    }

    /** Most recent submersion state (for the damage system + HUD). */
    private Submersion lastSubmersion;

    /** Liquid the player is currently inside, or null when dry. */
    public BlockType getSubmergedLiquid() {
        return lastSubmersion != null ? lastSubmersion.liquid : null;
    }

    private static long getStateAt(World world, int x, int y, int z) {
        // State-only lookup: no AbstractBlock allocation, and never
        // synchronously loads/generates a chunk from the physics thread.
        return world.getState(x, y, z);
    }

    public static final class AABB {
        public final double minX, minY, minZ;
        public final double maxX, maxY, maxZ;

        public AABB(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            this.minX = minX; this.minY = minY; this.minZ = minZ;
            this.maxX = maxX; this.maxY = maxY; this.maxZ = maxZ;
        }

        public AABB offset(double ox, double oy, double oz) {
            return new AABB(minX + ox, minY + oy, minZ + oz, maxX + ox, maxY + oy, maxZ + oz);
        }

        private boolean overlap1D(double a0, double a1, double b0, double b1) {
            return a1 > b0 && a0 < b1;
        }
        private boolean overlapX(AABB o) { return overlap1D(minX, maxX, o.minX, o.maxX); }
        private boolean overlapY(AABB o) { return overlap1D(minY, maxY, o.minY, o.maxY); }
        private boolean overlapZ(AABB o) { return overlap1D(minZ, maxZ, o.minZ, o.maxZ); }

        public boolean overlaps(AABB o) {
            return overlapX(o) && overlapY(o) && overlapZ(o);
        }

        /** Face tolerance for the swept guards. A box may sit up to ~1 ULP
         *  inside a face after a clamped move (float rounding of
         *  {@code pos += delta}); without tolerance the guard would skip the
         *  collider on the next tick and tunnel. With EPS, sub-EPS penetration
         *  still clamps - and the gap term (maxX - moving.minX) goes slightly
         *  positive, nudging the box back exactly flush. */
        static final double FACE_EPS = 1e-3;

        // Swept clamp along one axis. MC semantics + FACE_EPS: colliders the
        // mover deeply overlaps are skipped (never a trap - depenetration
        // ejects those), while drift-scale penetration still constrains.
        public double collideX(AABB moving, double dx) {
            if (!overlapY(moving) || !overlapZ(moving)) return dx;
            if (dx > 0 && moving.maxX <= minX + FACE_EPS)      dx = Math.min(dx, minX - moving.maxX);
            else if (dx < 0 && moving.minX >= maxX - FACE_EPS) dx = Math.max(dx, maxX - moving.minX);
            return dx;
        }
        public double collideY(AABB moving, double dy) {
            if (!overlapX(moving) || !overlapZ(moving)) return dy;
            if (dy > 0 && moving.maxY <= minY + FACE_EPS)      dy = Math.min(dy, minY - moving.maxY);
            else if (dy < 0 && moving.minY >= maxY - FACE_EPS) dy = Math.max(dy, maxY - moving.minY);
            return dy;
        }
        public double collideZ(AABB moving, double dz) {
            if (!overlapX(moving) || !overlapY(moving)) return dz;
            if (dz > 0 && moving.maxZ <= minZ + FACE_EPS)      dz = Math.min(dz, minZ - moving.maxZ);
            else if (dz < 0 && moving.minZ >= maxZ - FACE_EPS) dz = Math.max(dz, maxZ - moving.minZ);
            return dz;
        }
    }
}
