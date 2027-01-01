package net.openvoxel.engine.rendering;

import org.joml.Matrix4f;

/** A camera-relative light matrix whose texel grid is anchored in world space.
 *  Compute the light-space center in double precision before converting to
 *  relative floats; moving (or recaching) the camera never rotates or slides
 *  the texel grid over stationary blocks. */
final class StableShadowProjection {
    private static final double TWO_PI = 2.0 * Math.PI;
    private static final int SUN_STEPS = 4096;

    private StableShadowProjection() {}

    static int sunStep(float sunY, float sunZ) {
        return (int)Math.round(Math.atan2(sunY, sunZ) * SUN_STEPS / TWO_PI);
    }

    static float sunY(int step) { return (float)Math.sin(step * TWO_PI / SUN_STEPS); }
    static float sunZ(int step) { return (float)Math.cos(step * TWO_PI / SUN_STEPS); }
    static float texelSize(float radius, int resolution) { return 2f * radius / resolution; }
    static float depthRange(float radius) { return 2f * (radius + 240f) - 1f; }

    static Matrix4f set(Matrix4f out, float radius, int resolution, float sy, float sz,
                        double eyeX, double eyeY, double eyeZ) {
        double norm = Math.hypot(sy, sz);
        double dy = sy / norm, dz = sz / norm;
        // lookAt(sun, center, +X) has right = (0,-sunZ,sunY), up = +X.
        double right = -dz * eyeY + dy * eyeZ;
        double up = eyeX;
        double along = dy * eyeY + dz * eyeZ;
        // A 16-texel coarse recenter leaves plenty of map coverage and makes
        // movement refreshes whole-texel translations (no subpixel phase).
        double grid = texelSize(radius, resolution) * 16.0;
        double dr = Math.rint(right / grid) * grid - right;
        double du = Math.rint(up / grid) * grid - up;
        // Keep depth quantization stable too. The clip range is very generous.
        double dd = Math.rint(along / 4.0) * 4.0 - along;
        float centerX = (float)du;
        float centerY = (float)(-dz * dr + dy * dd);
        float centerZ = (float)(dy * dr + dz * dd);
        float dist = radius + 240f;
        return out.identity().ortho(-radius, radius, -radius, radius, 1f, dist * 2f)
                .lookAt(0f, (float)dy*dist, (float)dz*dist, 0f,0f,0f, 1f,0f,0f)
                .translate(-centerX, -centerY, -centerZ);
    }
}
