package net.openvoxel.engine.physics;

// TODO: replace in favor or model bounding box
public final class AABB {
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

    public static final double FACE_EPS = 1e-3;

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
