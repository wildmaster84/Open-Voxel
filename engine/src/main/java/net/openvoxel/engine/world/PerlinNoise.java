package net.openvoxel.engine.world;

import java.util.Random;

public class PerlinNoise {
    /** Doubled permutation table — classic Perlin needs exactly 512 entries
     *  (p[p[X]+Y+1] can index 511). Independent of world height on purpose. */
    private static final int PERM_SIZE = 512;
    private final int[] p = new int[PERM_SIZE];

    public PerlinNoise(long seed) {
        int[] perm = new int[256];
        for (int i = 0; i < 256; i++) perm[i] = i;
        Random r = new Random(seed);
        // Fisher–Yates
        for (int i = 255; i > 0; i--) {
            int j = r.nextInt(i + 1);
            int t = perm[i]; perm[i] = perm[j]; perm[j] = t;
        }
        // duplicate
        for (int i = 0; i < PERM_SIZE; i++) p[i] = perm[i & 255];
    }

    private static double fade(double t) { return t * t * t * (t * (t * 6 - 15) + 10); }
    private static double lerp(double a, double b, double t) { return a + t * (b - a); }
    private static double grad(int hash, double x, double y) {
        // 8 gradient directions
        switch (hash & 7) {
            case 0: return  x + y;
            case 1: return  x - y;
            case 2: return -x + y;
            case 3: return -x - y;
            case 4: return  x;
            case 5: return -x;
            case 6: return  y;
            default: return -y;
        }
    }

    /** Returns noise in [-1, 1] */
    double noise(double x, double y) {
        int X = (int)Math.floor(x) & 255;
        int Y = (int)Math.floor(y) & 255;
        double xf = x - Math.floor(x);
        double yf = y - Math.floor(y);

        int aa = p[p[X] + Y];
        int ab = p[p[X] + Y + 1];
        int ba = p[p[X + 1] + Y];
        int bb = p[p[X + 1] + Y + 1];

        double u = fade(xf);
        double v = fade(yf);

        double x1 = lerp(grad(aa, xf,     yf),     grad(ba, xf - 1, yf),     u);
        double x2 = lerp(grad(ab, xf, yf - 1),    grad(bb, xf - 1, yf - 1), u);
        return lerp(x1, x2, v);
    }

    /** Fractal Brownian Motion (octaves), result in [-1, 1] (approx). */
    double fbm(double x, double y, int octaves, double lacunarity, double gain) {
        double amp = 1.0;
        double freq = 1.0;
        double sum = 0.0;
        double ampSum = 0.0;
        for (int i = 0; i < octaves; i++) {
            sum += amp * noise(x * freq, y * freq);
            ampSum += amp;
            amp *= gain;         // persistence
            freq *= lacunarity;  // frequency growth
        }
        return sum / ampSum; // normalize to roughly [-1,1]
    }

    /** Classic Perlin 3D gradient table. True 3D keeps cave tunnels
     *  continuous in all directions (slice-interpolated 2D planes pinch off). */
    private static final double[][] GRADS3 = {
        {1,1,0}, {-1,1,0}, {1,-1,0}, {-1,-1,0},
        {1,0,1}, {-1,0,1}, {1,0,-1}, {-1,0,-1},
        {0,1,1}, {0,-1,1}, {0,1,-1}, {0,-1,-1},
        {1,1,0}, {0,-1,1}, {-1,1,0}, {0,-1,-1}
    };

    /** Creates a vertical-column sampler for 3D noise at fixed (x, z). */
    ColumnSampler columnSampler(double x, double z) {
        return new ColumnSampler(x, z);
    }

    /** Samples 3D noise along a vertical line. Corner-gradient dot products
     *  are linear in the Y distance, so each Y-lattice row's xz-lerped value
     *  caches as (A + B*dy); rows are recomputed only when the sample crosses
     *  a lattice boundary — for low Y frequencies (cave shafts) that means
     *  dozens of samples cost one lerp each instead of a full 8-corner
     *  evaluation. */
    final class ColumnSampler {
        private final int X, Z;
        private final double xf, zf, u, w;
        private int row = Integer.MIN_VALUE;
        private final double[] r0 = new double[2];
        private final double[] r1 = new double[2];

        private ColumnSampler(double x, double z) {
            X = (int) Math.floor(x) & 255;
            Z = (int) Math.floor(z) & 255;
            xf = x - Math.floor(x);
            zf = z - Math.floor(z);
            u = fade(xf);
            w = fade(zf);
        }

        double sample(double y) {
            int Yf = (int) Math.floor(y);
            double yf = y - Yf;
            if (Yf != row) {
                row = Yf;
                rowCoeffs(Yf & 255, r0);
                rowCoeffs((Yf + 1) & 255, r1);
            }
            double bottom = r0[0] + r0[1] * yf;
            double top = r1[0] + r1[1] * (yf - 1);
            return lerp(bottom, top, fade(yf));
        }

        /** xz-lerped linear coefficients {A, B} for lattice row Y:
         *  row value = A + B*dy. */
        private void rowCoeffs(int Y, double[] out) {
            int A = p[X] + Y, AA = p[A] + Z, AB = p[A + 1] + Z;
            int B = p[X + 1] + Y, BA = p[B] + Z, BB = p[B + 1] + Z;
            double a00 = cornerA(p[AA], xf, zf),         b00 = cornerB(p[AA]);
            double a10 = cornerA(p[BA], xf - 1, zf),     b10 = cornerB(p[BA]);
            double a01 = cornerA(p[AB], xf, zf - 1),     b01 = cornerB(p[AB]);
            double a11 = cornerA(p[BB], xf - 1, zf - 1), b11 = cornerB(p[BB]);
            out[0] = lerp(lerp(a00, a10, u), lerp(a01, a11, u), w);
            out[1] = lerp(lerp(b00, b10, u), lerp(b01, b11, u), w);
        }

        /** gx*dx + gz*dz (the y-independent part of the corner dot). */
        private double cornerA(int hash, double dx, double dz) {
            double[] g = GRADS3[hash & 15];
            return g[0] * dx + g[2] * dz;
        }

        /** gy (the y-coefficient of the corner dot). */
        private double cornerB(int hash) {
            return GRADS3[hash & 15][1];
        }
    }
}
