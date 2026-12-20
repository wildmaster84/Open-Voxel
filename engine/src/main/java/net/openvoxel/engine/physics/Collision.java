package net.openvoxel.engine.physics;

import net.openvoxel.engine.entity.Entity;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.BlockShape;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;
import net.openvoxel.engine.world.block.StairCorners;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;

public final class Collision {
    private Collision() {}

    private static final double PAD = 0.001;
    private static final long MAX_SCAN = 64;
    public static final int BLOCKED_X = 1;
    public static final int BLOCKED_Z = 2;

    public static AABB box(double x, double y, double z, double width, double depth, double height) {
        double halfW = width * 0.5;
        double halfD = depth * 0.5;
        return new AABB(x - halfW, y, z - halfD, x + halfW, y + height, z + halfD);
    }

    public static List<AABB> nearbyColliders(World world, AABB box, double dx, double dy, double dz) {
        return nearbyColliders(world, box, dx, dy, dz, null);
    }

    public static List<AABB> nearbyColliders(World world, AABB box, double dx, double dy, double dz,
                                             Entity ignore) {
        double minX = Math.min(box.minX, box.minX + dx) - PAD;
        double minY = Math.min(box.minY, box.minY + dy) - PAD;
        double minZ = Math.min(box.minZ, box.minZ + dz) - PAD;
        double maxX = Math.max(box.maxX, box.maxX + dx) + PAD;
        double maxY = Math.max(box.maxY, box.maxY + dy) + PAD;
        double maxZ = Math.max(box.maxZ, box.maxZ + dz) + PAD;

        long lx0 = (long) Math.floor(minX) - 1, lx1 = (long) Math.floor(maxX) + 1;
        long ly0 = (long) Math.floor(minY) - 1, ly1 = (long) Math.floor(maxY) + 1;
        long lz0 = (long) Math.floor(minZ) - 1, lz1 = (long) Math.floor(maxZ) + 1;
        if (lx1 - lx0 > MAX_SCAN) { long c = (lx0 + lx1) / 2; lx0 = c - MAX_SCAN / 2; lx1 = c + MAX_SCAN / 2; }
        if (ly1 - ly0 > MAX_SCAN) { long c = (ly0 + ly1) / 2; ly0 = c - MAX_SCAN / 2; ly1 = c + MAX_SCAN / 2; }
        if (lz1 - lz0 > MAX_SCAN) { long c = (lz0 + lz1) / 2; lz0 = c - MAX_SCAN / 2; lz1 = c + MAX_SCAN / 2; }

        ArrayList<AABB> out = new ArrayList<>();
        for (long y = ly0; y <= ly1; y++) {
            if (y < 0 || y >= Chunk.HEIGHT) continue;
            for (long z = lz0; z <= lz1; z++) {
                for (long x = lx0; x <= lx1; x++) {
                    long state = world.getState((int) x, (int) y, (int) z);
                    if (state == 0) continue;

                    BlockType type = BlockType.fromId(BlockState.typeId(state));
                    if (!type.isSolid()) continue;

                    collisionBoxesForState(world, state, out, (int) x, (int) y, (int) z);
                }
            }
        }

        return out;
    }

    private static final double OBB_PAD = 1e-4;

    public static boolean overlapsObb(AABB box, Entity e) {
        double th = Math.toRadians(e.yaw);
        double c = Math.cos(th), s = Math.sin(th);
        double ac = Math.abs(c), as = Math.abs(s);
        double hx = e.width * 0.5, hy = e.height * 0.5, hz = e.depth * 0.5;
        double ocx = e.position.x, ocy = e.position.y + e.hitboxOffsetY + hy, ocz = e.position.z;
        double ahx = (box.maxX - box.minX) * 0.5, ahy = (box.maxY - box.minY) * 0.5,
               ahz = (box.maxZ - box.minZ) * 0.5;
        double dx = (box.minX + box.maxX) * 0.5 - ocx;
        double dy = (box.minY + box.maxY) * 0.5 - ocy;
        double dz = (box.minZ + box.maxZ) * 0.5 - ocz;
        double du = dx * c - dz * s;
        double dw = dx * s + dz * c;
        if (ahx + hx * ac + hz * as <= Math.abs(dx)) return false;
        if (ahy + hy <= Math.abs(dy)) return false;
        if (ahz + hx * as + hz * ac <= Math.abs(dz)) return false;
        if (ahx * ac + ahz * as + hx <= Math.abs(du)) return false;
        if (ahx * as + ahz * ac + hz <= Math.abs(dw)) return false;
        return true;
    }

    public static boolean depenetrateObb(Vector3d pos, double width, double depth,
                                         double height, double offsetY, Entity e) {
        double[] m = new double[3];
        if (obbMtv(pos, width, depth, height, offsetY, e, m) <= 0) return false;
        pos.x += m[0];
        pos.z += m[2];
        return true;
    }

    private static double obbMtv(Vector3d pos, double width, double depth,
                                 double height, double offsetY, Entity e, double[] out) {
        double th = Math.toRadians(e.yaw);
        double c = Math.cos(th), s = Math.sin(th);
        double ac = Math.abs(c), as = Math.abs(s);
        double hx = e.width * 0.5, hy = e.height * 0.5, hz = e.depth * 0.5;
        double ocx = e.position.x, ocy = e.position.y + e.hitboxOffsetY + hy, ocz = e.position.z;
        double ahx = width * 0.5, ahy = height * 0.5, ahz = depth * 0.5;
        double dx = pos.x - ocx;
        double dy = (pos.y + offsetY + ahy) - ocy;
        double dz = pos.z - ocz;
        double du = dx * c - dz * s;
        double dw = dx * s + dz * c;
        double ovY = ahy + hy - Math.abs(dy);
        if (ovY <= 0) return ovY;

        double ovX = ahx + hx * ac + hz * as - Math.abs(dx);
        double ovZ = ahz + hx * as + hz * ac - Math.abs(dz);
        double ovU = ahx * ac + ahz * as + hx - Math.abs(du);
        double ovW = ahx * as + ahz * ac + hz - Math.abs(dw);
        double min = Math.min(Math.min(ovX, ovZ), Math.min(ovU, ovW));
        if (min <= 0) return min;

        double push = min + OBB_PAD;
        if (min == ovX) {
            out[0] = (dx >= 0 ? 1 : -1) * push;
        } else if (min == ovZ) {
            out[2] = (dz >= 0 ? 1 : -1) * push;
        } else if (min == ovU) {
            double sign = du >= 0 ? 1 : -1;
            out[0] = sign * c * push;
            out[2] = sign * -s * push;
        } else {
            double sign = dw >= 0 ? 1 : -1;
            out[0] = sign * s * push;
            out[2] = sign * c * push;
        }
        return min;
    }

    private static void pushEntityBy(World world, Entity e, double dx, double dz) {
        if (e == null || (dx == 0 && dz == 0)) return;
        moveHorizontal(world, e.position, e.width, e.depth, e.height, e.hitboxOffsetY,
                e.stepHeight, dx, dz, false, null);
    }

    private static boolean repelEntity(World world, Vector3d pos, double width, double depth,
                                       double height, double offsetY, Entity e) {
        double[] m = new double[3];
        if (obbMtv(pos, width, depth, height, offsetY, e, m) <= 0) return false;
        pos.x += m[0] * 0.5;
        pos.z += m[2] * 0.5;
        pushEntityBy(world, e, -m[0] * 0.5, -m[2] * 0.5);
        return true;
    }

    public static boolean depenetrateEntities(World world, Vector3d pos, double width,
                                              double depth, double height, double offsetY,
                                              Entity ignore) {
        if (world == null) return false;
        boolean moved = false;
        for (int pass = 0; pass < 4; pass++) {
            boolean any = false;
            for (Entity e : world.entities()) {
                if (e == ignore || !e.solid) continue;
                if (repelEntity(world, pos, width, depth, height, offsetY, e)) any = true;
            }
            if (!any) break;
            moved = true;
        }
        return moved;
    }

    public static boolean overlapIntervalX(Entity e, double mz, double ahx, double ahz,
                                           double[] out) {
        double th = Math.toRadians(e.yaw);
        double c = Math.cos(th), s = Math.sin(th);
        double ac = Math.abs(c), as = Math.abs(s);
        double hx = e.width * 0.5, hz = e.depth * 0.5;
        double ocx = e.position.x, ocz = e.position.z;
        double rOx = hx * ac + hz * as;
        double rOz = hx * as + hz * ac;
        double rAu = ahx * ac + ahz * as;
        double rAw = ahx * as + ahz * ac;

        if (Math.abs(mz - ocz) >= ahz + rOz) return false;
        double lo = ocx - (ahx + rOx), hi = ocx + (ahx + rOx);

        double du = (mz - ocz) * s;
        double bu = rAu + hx;
        if (Math.abs(c) < 1e-9) {
            if (Math.abs(du) >= bu) return false;
        } else {
            double a = ocx + (du - bu) / c, b = ocx + (du + bu) / c;
            if (a > b) { double tmp = a; a = b; b = tmp; }
            lo = Math.max(lo, a); hi = Math.min(hi, b);
        }

        double dw = (mz - ocz) * c;
        double bw = rAw + hz;
        if (Math.abs(s) < 1e-9) {
            if (Math.abs(dw) >= bw) return false;
        } else {
            double a = ocx + (-bw - dw) / s, b = ocx + (bw - dw) / s;
            if (a > b) { double tmp = a; a = b; b = tmp; }
            lo = Math.max(lo, a); hi = Math.min(hi, b);
        }

        if (lo >= hi) return false;
        out[0] = lo; out[1] = hi;
        return true;
    }

    public static boolean overlapIntervalZ(Entity e, double mx, double ahx, double ahz,
                                           double[] out) {
        double th = Math.toRadians(e.yaw);
        double c = Math.cos(th), s = Math.sin(th);
        double ac = Math.abs(c), as = Math.abs(s);
        double hx = e.width * 0.5, hz = e.depth * 0.5;
        double ocx = e.position.x, ocz = e.position.z;
        double rOx = hx * ac + hz * as;
        double rOz = hx * as + hz * ac;
        double rAu = ahx * ac + ahz * as;
        double rAw = ahx * as + ahz * ac;

        if (Math.abs(mx - ocx) >= ahx + rOx) return false;
        double lo = ocz - (ahz + rOz), hi = ocz + (ahz + rOz);

        double du = (mx - ocx) * c;
        double bu = rAu + hx;
        if (Math.abs(s) < 1e-9) {
            if (Math.abs(du) >= bu) return false;
        } else {
            double a = ocz + (du - bu) / s, b = ocz + (du + bu) / s;
            if (a > b) { double tmp = a; a = b; b = tmp; }
            lo = Math.max(lo, a); hi = Math.min(hi, b);
        }

        double dw = (mx - ocx) * s;
        double bw = rAw + hz;
        if (Math.abs(c) < 1e-9) {
            if (Math.abs(dw) >= bw) return false;
        } else {
            double a = ocz + (-bw - dw) / c, b = ocz + (bw - dw) / c;
            if (a > b) { double tmp = a; a = b; b = tmp; }
            lo = Math.max(lo, a); hi = Math.min(hi, b);
        }

        if (lo >= hi) return false;
        out[0] = lo; out[1] = hi;
        return true;
    }

    private static double sweepEntitiesX(World world, Vector3d pos, double width, double depth,
                                         double height, double offsetY, Entity ignore,
                                         double delta, Entity[] blocker) {
        double ahx = width * 0.5, ahz = depth * 0.5;
        double y0 = pos.y + offsetY, y1 = y0 + height;
        double cur = pos.x, next = cur + delta;
        double[] iv = new double[2];
        for (Entity e : world.entities()) {
            if (e == ignore || !e.solid) continue;
            double ey0 = e.position.y + e.hitboxOffsetY;
            if (y1 <= ey0 || y0 >= ey0 + e.height) continue;
            if (!overlapIntervalX(e, pos.z, ahx, ahz, iv)) continue;
            if (delta > 0 && cur <= iv[0] && next > iv[0]) { next = iv[0]; if (blocker != null) blocker[0] = e; }
            else if (delta < 0 && cur >= iv[1] && next < iv[1]) { next = iv[1]; if (blocker != null) blocker[0] = e; }
        }
        return next - cur;
    }

    private static double sweepEntitiesZ(World world, Vector3d pos, double width, double depth,
                                         double height, double offsetY, Entity ignore,
                                         double delta, Entity[] blocker) {
        double ahx = width * 0.5, ahz = depth * 0.5;
        double y0 = pos.y + offsetY, y1 = y0 + height;
        double cur = pos.z, next = cur + delta;
        double[] iv = new double[2];
        for (Entity e : world.entities()) {
            if (e == ignore || !e.solid) continue;
            double ey0 = e.position.y + e.hitboxOffsetY;
            if (y1 <= ey0 || y0 >= ey0 + e.height) continue;
            if (!overlapIntervalZ(e, pos.x, ahx, ahz, iv)) continue;
            if (delta > 0 && cur <= iv[0] && next > iv[0]) { next = iv[0]; if (blocker != null) blocker[0] = e; }
            else if (delta < 0 && cur >= iv[1] && next < iv[1]) { next = iv[1]; if (blocker != null) blocker[0] = e; }
        }
        return next - cur;
    }

    private static final int MAX_PUSH_DEPTH = 4;

    private static void pushEntity(World world, Entity e, double dx, double dz, int depth) {
        if (e == null || (dx == 0 && dz == 0)) return;
        moveHorizontal(world, e.position, e.width, e.depth, e.height, e.hitboxOffsetY,
                e.stepHeight, dx, dz, false, e, depth + 1);
    }

    public static double rayObb(Vector3d origin, Vector3d dir, Entity e) {
        double th = Math.toRadians(e.yaw);
        double c = Math.cos(th), s = Math.sin(th);
        double hx = e.width * 0.5, hy = e.height * 0.5, hz = e.depth * 0.5;
        double ocx = e.position.x, ocy = e.position.y + e.hitboxOffsetY + hy, ocz = e.position.z;

        double rx = origin.x - ocx, ry = origin.y - ocy, rz = origin.z - ocz;
        double ox = rx * c - rz * s;
        double oz = rx * s + rz * c;
        double dx = dir.x * c - dir.z * s;
        double dz = dir.x * s + dir.z * c;
        double dy = dir.y;

        double tmin = 0, tmax = Double.POSITIVE_INFINITY;
        if (Math.abs(dx) < 1e-9) {
            if (ox < -hx || ox > hx) return Double.POSITIVE_INFINITY;
        } else {
            double t1 = (-hx - ox) / dx, t2 = (hx - ox) / dx;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            tmin = Math.max(tmin, t1); tmax = Math.min(tmax, t2);
            if (tmin > tmax) return Double.POSITIVE_INFINITY;
        }
        if (Math.abs(dy) < 1e-9) {
            if (ry < -hy || ry > hy) return Double.POSITIVE_INFINITY;
        } else {
            double t1 = (-hy - ry) / dy, t2 = (hy - ry) / dy;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            tmin = Math.max(tmin, t1); tmax = Math.min(tmax, t2);
            if (tmin > tmax) return Double.POSITIVE_INFINITY;
        }
        if (Math.abs(dz) < 1e-9) {
            if (oz < -hz || oz > hz) return Double.POSITIVE_INFINITY;
        } else {
            double t1 = (-hz - oz) / dz, t2 = (hz - oz) / dz;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            tmin = Math.max(tmin, t1); tmax = Math.min(tmax, t2);
            if (tmin > tmax) return Double.POSITIVE_INFINITY;
        }
        return tmin;
    }

    private static void collisionBoxesForState(World world, long state, List<AABB> out,
                                               int bx, int by, int bz) {
        BlockType type = BlockType.fromId(BlockState.typeId(state));
        if (type.getShape() == BlockShape.STAIRS) {
            for (AABB local : StairCorners.collisionBoxes(world, bx, by, bz, state)) {
                out.add(local.offset(bx, by, bz));
            }
            return;
        }
        for (AABB local : type.getShape().collisionBoxes(state)) {
            out.add(local.offset(bx, by, bz));
        }
    }

    public static double collideX(AABB moving, List<AABB> colliders, double dx) {
        double out = dx;
        for (AABB c : colliders) out = c.collideX(moving, out);
        return out;
    }
    public static double collideY(AABB moving, List<AABB> colliders, double dy) {
        double out = dy;
        for (AABB c : colliders) out = c.collideY(moving, out);
        return out;
    }
    public static double collideZ(AABB moving, List<AABB> colliders, double dz) {
        double out = dz;
        for (AABB c : colliders) out = c.collideZ(moving, out);
        return out;
    }

    public static boolean overlapsAny(World world, AABB box) {
        return overlapsAny(world, box, null);
    }

    public static boolean overlapsAny(World world, AABB box, Entity ignore) {
        for (AABB c : nearbyColliders(world, box, 0, 0, 0, ignore)) {
            if (c.overlaps(box)) return true;
        }
        if (ignore != null) {
            for (Entity e : world.entities()) {
                if (e == ignore || !e.solid) continue;
                if (overlapsObb(box, e)) return true;
            }
        }
        return false;
    }

    public static boolean depenetrate(World world, Vector3d pos, double width, double depth,
                                      double height, double offsetY) {
        return depenetrate(world, pos, width, depth, height, offsetY, null);
    }

    public static boolean depenetrate(World world, Vector3d pos, double width, double depth,
                                      double height, double offsetY, Entity ignore) {
        boolean moved = false;
        for (int pass = 0; pass < 6; pass++) {
            AABB box = box(pos.x, pos.y + offsetY, pos.z, width, depth, height);
            AABB best = null;
            double bestDepth = 0;
            int bestAxis = 0;
            for (AABB c : nearbyColliders(world, box, 0, 0, 0, ignore)) {
                if (!c.overlaps(box)) continue;
                double ox = Math.min(box.maxX, c.maxX) - Math.max(box.minX, c.minX);
                double oy = Math.min(box.maxY, c.maxY) - Math.max(box.minY, c.minY);
                double oz = Math.min(box.maxZ, c.maxZ) - Math.max(box.minZ, c.minZ);
                double minOverlap = Math.min(ox, Math.min(oy, oz));
                if (minOverlap > bestDepth) {
                    bestDepth = minOverlap;
                    best = c;
                    bestAxis = minOverlap == ox ? 0 : (minOverlap == oy ? 1 : 2);
                }
            }
            if (best == null) break;
            if (bestDepth <= AABB.FACE_EPS) break;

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
            moved = true;
        }

        if (ignore != null) {
            for (int pass = 0; pass < 4; pass++) {
                boolean any = false;
                for (Entity e : world.entities()) {
                    if (e == ignore || !e.solid) continue;
                    if (repelEntity(world, pos, width, depth, height, offsetY, e)) any = true;
                }
                if (!any) break;
                moved = true;
            }
        }

        AABB box = box(pos.x, pos.y + offsetY, pos.z, width, depth, height);
        double top = Double.NEGATIVE_INFINITY;
        for (AABB c : nearbyColliders(world, box, 0, 0, 0, ignore)) {
            if (c.overlaps(box)) top = Math.max(top, c.maxY);
        }
        if (top > Double.NEGATIVE_INFINITY) {
            pos.y = top - offsetY;
            moved = true;
        }
        return moved;
    }

    public static boolean tryStepUp(World world, Vector3d pos, double width, double depth,
                                    double height, double offsetY, double stepHeight,
                                    double dx, double dz, double appliedX, double appliedZ) {
        return tryStepUp(world, pos, width, depth, height, offsetY, stepHeight,
                dx, dz, appliedX, appliedZ, null);
    }

    public static boolean tryStepUp(World world, Vector3d pos, double width, double depth,
                                    double height, double offsetY, double stepHeight,
                                    double dx, double dz, double appliedX, double appliedZ,
                                    Entity ignore) {
        double baseX = pos.x - appliedX, baseY = pos.y, baseZ = pos.z - appliedZ;
        AABB raised = box(baseX, baseY + offsetY + stepHeight, baseZ, width, depth, height);
        if (overlapsAny(world, raised, ignore)) return false;

        double rx = dx, rz = dz;
        if (dx != 0) rx = collideX(raised, nearbyColliders(world, raised, dx, 0, 0, ignore), dx);
        AABB r2 = raised.offset(rx, 0, 0);
        if (dz != 0) rz = collideZ(r2, nearbyColliders(world, r2, 0, 0, dz, ignore), dz);
        r2 = r2.offset(0, 0, rz);

        double gained = Math.hypot(rx - appliedX, rz - appliedZ);
        if (gained < 1e-4) return false;

        double drop = collideY(r2, nearbyColliders(world, r2, 0, -stepHeight, 0, ignore), -stepHeight);
        if (drop <= -stepHeight + 1e-6) return false;
        AABB landing = r2.offset(0, drop, 0);
        if (overlapsAny(world, landing, ignore)) return false;

        pos.x = landing.minX + width * 0.5;
        pos.y = landing.minY - offsetY;
        pos.z = landing.minZ + depth * 0.5;
        return true;
    }

    public static int moveHorizontal(World world, Vector3d pos, double width, double depth,
                                     double height, double offsetY, double stepHeight,
                                     double dx, double dz, boolean allowStepUp) {
        return moveHorizontal(world, pos, width, depth, height, offsetY, stepHeight,
                dx, dz, allowStepUp, null);
    }

    public static int moveHorizontal(World world, Vector3d pos, double width, double depth,
                                     double height, double offsetY, double stepHeight,
                                     double dx, double dz, boolean allowStepUp, Entity ignore) {
        return moveHorizontal(world, pos, width, depth, height, offsetY, stepHeight,
                dx, dz, allowStepUp, ignore, 0);
    }

    private static int moveHorizontal(World world, Vector3d pos, double width, double depth,
                                      double height, double offsetY, double stepHeight,
                                      double dx, double dz, boolean allowStepUp, Entity ignore,
                                      int pushDepth) {
        AABB box = box(pos.x, pos.y + offsetY, pos.z, width, depth, height);
        double appliedX = 0, appliedZ = 0;
        Entity[] blocker = new Entity[1];
        if (dx != 0) {
            double blockX = collideX(box, nearbyColliders(world, box, dx, 0, 0, ignore), dx);
            appliedX = blockX;
            if (ignore != null) {
                appliedX = sweepEntitiesX(world, pos, width, depth, height, offsetY,
                        ignore, blockX, blocker);
                if (blocker[0] != null && pushDepth < MAX_PUSH_DEPTH) {
                    // repel: the blocker takes half the blocked travel, the mover the rest
                    pushEntity(world, blocker[0], (blockX - appliedX) * 0.5, 0, pushDepth);
                    blocker[0] = null;
                    appliedX = sweepEntitiesX(world, pos, width, depth, height, offsetY,
                            ignore, blockX, blocker);
                }
            }
            box = box.offset(appliedX, 0, 0);
            pos.x += appliedX;
        }
        if (dz != 0) {
            double blockZ = collideZ(box, nearbyColliders(world, box, 0, 0, dz, ignore), dz);
            appliedZ = blockZ;
            if (ignore != null) {
                appliedZ = sweepEntitiesZ(world, pos, width, depth, height, offsetY,
                        ignore, blockZ, blocker);
                if (blocker[0] != null && pushDepth < MAX_PUSH_DEPTH) {
                    pushEntity(world, blocker[0], 0, (blockZ - appliedZ) * 0.5, pushDepth);
                    blocker[0] = null;
                    appliedZ = sweepEntitiesZ(world, pos, width, depth, height, offsetY,
                            ignore, blockZ, blocker);
                }
            }
            pos.z += appliedZ;
        }
        boolean blockedX = dx != 0 && Math.abs(appliedX - dx) > 1e-6;
        boolean blockedZ = dz != 0 && Math.abs(appliedZ - dz) > 1e-6;
        if ((blockedX || blockedZ) && allowStepUp && stepHeight > 0
                && tryStepUp(world, pos, width, depth, height, offsetY, stepHeight,
                        dx, dz, appliedX, appliedZ, ignore)) {
            return 0;
        }
        if (ignore != null) {
            double beforeX = pos.x, beforeZ = pos.z;
            if (depenetrateEntities(world, pos, width, depth, height, offsetY, ignore)) {
                if (dx != 0 && (pos.x - beforeX) * dx < 0) blockedX = true;
                if (dz != 0 && (pos.z - beforeZ) * dz < 0) blockedZ = true;
            }
        }
        return (blockedX ? BLOCKED_X : 0) | (blockedZ ? BLOCKED_Z : 0);
    }
}
