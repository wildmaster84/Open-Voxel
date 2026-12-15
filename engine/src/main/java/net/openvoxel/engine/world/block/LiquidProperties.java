package net.openvoxel.engine.world.block;

import java.util.HashMap;
import java.util.Map;

/**
 * Per-liquid behavior + presentation properties. One record per liquid
 * block type, registered by id — adding a future liquid (oil, acid, mud)
 * is a new BlockType constant with a registered LiquidProperties entry,
 * and physics/rendering/sim/HUD all pick it up automatically.
 *
 * All fields are per-game-tick values (20 Hz world tick).
 */
public final class LiquidProperties {

    // ---- presentation ----
    /** Fullscreen overlay tint (RGB 0..1) while the camera is inside. */
    public final float tintR, tintG, tintB;
    /** Overlay strength at full depth (0 = no overlay). */
    public final float tintStrength;

    // ---- physics ----
    /** Movement speed multiplier while the player box is inside. */
    public final float moveFactor;
    /** Damage per game tick (20 Hz) while submerged; 0 = harmless. */
    public final float damagePerTick;
    /** Gravity inside the liquid (blocks/s²). */
    public final float gravity;
    /** Swim-up accel while jump is held (blocks/s²). */
    public final float swimUpAccel;
    /** Vertical speed clamps inside the liquid. */
    public final float vyUpMax, vyDownMax;

    // ---- simulation ----
    /** Sim ticks between cell updates (higher = slower flow). */
    public final int flowDelayTicks;
    /** How far a source can spread horizontally (MC: water 7, lava 3 in the
     *  overworld). A source spreads to levels 1..spreadRange. */
    public final int spreadRange;
    /** MC source formation: flowing cells over solid ground with 2+ adjacent
     *  sources convert to sources. True for water; lava never forms sources. */
    public final boolean formsSources;

    private LiquidProperties(Builder b) {
        this.tintR = b.tintR; this.tintG = b.tintG; this.tintB = b.tintB;
        this.tintStrength = b.tintStrength;
        this.moveFactor = b.moveFactor;
        this.damagePerTick = b.damagePerTick;
        this.gravity = b.gravity;
        this.swimUpAccel = b.swimUpAccel;
        this.vyUpMax = b.vyUpMax; this.vyDownMax = b.vyDownMax;
        this.flowDelayTicks = b.flowDelayTicks;
        this.spreadRange = b.spreadRange;
        this.formsSources = b.formsSources;
    }

    public static Builder builder() { return new Builder(); }

    /** Fallback for liquids without a registered entry. */
    public static final LiquidProperties DEFAULT = builder().build();

    // ---- registry ----
    private static final Map<Integer, LiquidProperties> BY_ID = new HashMap<>();

    public static void register(int blockId, LiquidProperties props) {
        BY_ID.put(blockId, props);
    }

    /** Properties for a liquid block id; never null (falls back to DEFAULT). */
    public static LiquidProperties of(int blockId) {
        LiquidProperties p = BY_ID.get(blockId);
        return p != null ? p : DEFAULT;
    }

    /** True when this liquid hurts anything standing in it. The amount is
     *  {@link #damagePerTick} (per 20 Hz game tick, so x20 for damage/sec) -
     *  a new liquid only has to register its own entry to be lethal, no
     *  lava-shaped special case anywhere. */
    public boolean doesDamage() { return damagePerTick > 0f; }

    static {
        // Water: swimmy, harmless, spreads far.
        register(BlockType.WATER.getId(), builder()
            .tint(0.12f, 0.38f, 0.65f).tintStrength(0.45f)
            .moveFactor(0.5f)
            .damagePerTick(0f)
            .gravity(-2.0f).swimUpAccel(6.0f)
            .vyClamps(3.0f, -1.3f)
            .flowDelayTicks(4).spreadRange(7)
            .formsSources(true)
            .build());
        // Lava: slow, deadly, spreads short, thick.
        register(BlockType.LAVA.getId(), builder()
            .tint(0.75f, 0.25f, 0.05f).tintStrength(0.7f)
            .moveFactor(0.3f)
            .damagePerTick(1.0f)   // 20 dmg/s → death in 5 s
            .gravity(-1.0f).swimUpAccel(2.5f)
            .vyClamps(1.5f, -0.8f)
            .flowDelayTicks(30).spreadRange(3)
            .formsSources(false)
            .build());
    }

    /** Fluent builder so new liquids read as one declarative block. */
    public static final class Builder {
        private float tintR = 0.2f, tintG = 0.3f, tintB = 0.5f;
        private float tintStrength = 0.45f;
        private float moveFactor = 0.5f;
        private float damagePerTick = 0f;
        private float gravity = -2.0f, swimUpAccel = 6.0f;
        private float vyUpMax = 3.0f, vyDownMax = -1.3f;
        private int flowDelayTicks = 4, spreadRange = 7;
        private boolean formsSources = true;

        public Builder tint(float r, float g, float b) { tintR = r; tintG = g; tintB = b; return this; }
        public Builder tintStrength(float s) { tintStrength = s; return this; }
        public Builder moveFactor(float f) { moveFactor = f; return this; }
        public Builder damagePerTick(float d) { damagePerTick = d; return this; }
        public Builder gravity(float g) { gravity = g; return this; }
        public Builder swimUpAccel(float a) { swimUpAccel = a; return this; }
        public Builder vyClamps(float up, float down) { vyUpMax = up; vyDownMax = down; return this; }
        public Builder flowDelayTicks(int t) { flowDelayTicks = t; return this; }
        public Builder spreadRange(int r) { spreadRange = r; return this; }
        public Builder formsSources(boolean f) { formsSources = f; return this; }
        public LiquidProperties build() { return new LiquidProperties(this); }
    }
}
