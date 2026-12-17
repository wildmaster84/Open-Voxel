package net.openvoxel.engine.world;

import java.util.Random;

public class PerlinNoise {

    private static final int PERM_SIZE = 512;
    private final int[] p = new int[PERM_SIZE];

    public PerlinNoise(long seed) {
        int[] perm = new int[256];
        for (int i = 0; i < 256; i++) perm[i] = i;
        Random r = new Random(seed);

        for (int i = 255; i > 0; i--) {
            int j = r.nextInt(i + 1);
            int t = perm[i]; perm[i] = perm[j]; perm[j] = t;
        }

        for (int i = 0; i < PERM_SIZE; i++) p[i] = perm[i & 255];
    }

    private static double fade(double t) { return t * t * t * (t * (t * 6 - 15) + 10); }
    private static double lerp(double a, double b, double t) { return a + t * (b - a); }
    private static double grad(int hash, double x, double y) {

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

    double fbm(double x, double y, int octaves, double lacunarity, double gain) {
        double amp = 1.0;
        double freq = 1.0;
        double sum = 0.0;
        double ampSum = 0.0;
        for (int i = 0; i < octaves; i++) {
            sum += amp * noise(x * freq, y * freq);
            ampSum += amp;
            amp *= gain;
            freq *= lacunarity;
        }
        return sum / ampSum;
    }

    private static final double[][] GRADS3 = {
        {1,1,0}, {-1,1,0}, {1,-1,0}, {-1,-1,0},
        {1,0,1}, {-1,0,1}, {1,0,-1}, {-1,0,-1},
        {0,1,1}, {0,-1,1}, {0,1,-1}, {0,-1,-1},
        {1,1,0}, {0,-1,1}, {-1,1,0}, {0,-1,-1}
    };

    ColumnSampler columnSampler(double x, double z) {
        return new ColumnSampler(x, z);
    }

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

        private double cornerA(int hash, double dx, double dz) {
            double[] g = GRADS3[hash & 15];
            return g[0] * dx + g[2] * dz;
        }

        private double cornerB(int hash) {
            return GRADS3[hash & 15][1];
        }
    }
}
