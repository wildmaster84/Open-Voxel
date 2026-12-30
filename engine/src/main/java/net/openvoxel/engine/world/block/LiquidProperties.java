package net.openvoxel.engine.world.block;

public final class LiquidProperties {

    public final float tintR, tintG, tintB;
    public final float tintStrength;
    public final float moveFactor;
    public final float damagePerTick;
    public final float gravity;
    public final float swimUpAccel;
    public final float vyUpMax, vyDownMax;
    public final int flowDelayTicks;
    public final int spreadRange;
    public final boolean formsSources;
    public final float flowSpeed;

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
        this.flowSpeed = b.flowSpeed;
    }

    public static Builder builder() { return new Builder(); }

    public static final LiquidProperties DEFAULT = builder().build();

    /** The liquid properties of that block type, or {@link #DEFAULT} if it is not a liquid. */
    public static LiquidProperties of(int blockId) {
        LiquidProperties p = BlockRegistry.byId(blockId).liquidProperties();
        return p != null ? p : DEFAULT;
    }

    public boolean doesDamage() { return damagePerTick > 0f; }

    public static final class Builder {
        private float tintR = 0.2f, tintG = 0.3f, tintB = 0.5f;
        private float tintStrength = 0.45f;
        private float moveFactor = 0.5f;
        private float damagePerTick = 0f;
        private float gravity = -2.0f, swimUpAccel = 6.0f;
        private float vyUpMax = 3.0f, vyDownMax = -1.3f;
        private int flowDelayTicks = 4, spreadRange = 7;
        private boolean formsSources = true;
        private float flowSpeed = 2.0f;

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
        public Builder flowSpeed(float s) { flowSpeed = s; return this; }
        public LiquidProperties build() { return new LiquidProperties(this); }
    }
}
