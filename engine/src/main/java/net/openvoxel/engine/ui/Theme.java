package net.openvoxel.engine.ui;

/**
 * Neon Voxel Dark - the shared OpenVoxel UI palette.
 * Matches the launcher and open-voxel.net: deep navy surfaces,
 * green/blue accents. Colors are linear float RGBA (hex / 255).
 */
public final class Theme {
    private Theme() {}

    /** App background #0b0d14 */
    public static final float[] BG          = {0.043f, 0.051f, 0.078f, 1f};
    /** Panel surface #111624 */
    public static final float[] PANEL       = {0.067f, 0.086f, 0.141f, 1f};
    /** Input/sunken surface #0d1119 */
    public static final float[] SUNKEN      = {0.051f, 0.067f, 0.098f, 1f};
    /** Panel border #2c3a5e */
    public static final float[] BORDER      = {0.173f, 0.227f, 0.369f, 1f};
    /** Hover surface #1a2338 */
    public static final float[] HOVER       = {0.102f, 0.137f, 0.220f, 1f};
    /** Selected surface #24314f */
    public static final float[] SELECTED    = {0.141f, 0.192f, 0.310f, 1f};

    /** Accent green #58e08d */
    public static final float[] GREEN       = {0.345f, 0.878f, 0.553f, 1f};
    /** Deep green #2fae62 */
    public static final float[] GREEN_DEEP  = {0.184f, 0.682f, 0.384f, 1f};
    /** Accent blue #4ec9f5 */
    public static final float[] BLUE        = {0.306f, 0.788f, 0.961f, 1f};

    /** Primary text #e8ecf4 */
    public static final float[] TEXT        = {0.910f, 0.925f, 0.957f, 1f};
    /** Secondary text #9aa4b8 */
    public static final float[] TEXT_DIM    = {0.604f, 0.643f, 0.722f, 1f};

    /** Error red #e05a5a */
    public static final float[] RED         = {0.878f, 0.353f, 0.353f, 1f};

    /** Modal dim overlay (black @ 55%) */
    public static final float[] OVERLAY     = {0f, 0f, 0f, 0.55f};
}