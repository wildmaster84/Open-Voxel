package net.openvoxel.engine.world.block;

import java.util.HashMap;
import java.util.Map;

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

    private static final Map<Integer, LiquidProperties> BY_ID = new HashMap<>();

    public static void register(int blockId, LiquidProperties props) {
        BY_ID.put(blockId, props);
    }

    public static LiquidProperties of(int blockId) {
        LiquidProperties p = BY_ID.get(blockId);
        return p != null ? p : DEFAULT;
    }

    public boolean doesDamage() { return damagePerTick > 0f; }

    static {
        register(BlockType.WATER.getId(), builder()
            .tint(0.12f, 0.38f, 0.65f).tintStrength(0.45f)
            .moveFactor(0.5f)
            .damagePerTick(0f)
            .gravity(-2.0f).swimUpAccel(6.0f)
            .vyClamps(3.0f, -1.3f)
            .flowDelayTicks(4).spreadRange(7)
            .flowSpeed(2.0f)
            .formsSources(true)
            .build());
        register(BlockType.LAVA.getId(), builder()
            .tint(0.75f, 0.25f, 0.05f).tintStrength(0.7f)
            .moveFactor(0.3f)
            .damagePerTick(1.0f)
            .gravity(-1.0f).swimUpAccel(2.5f)
            .vyClamps(1.5f, -0.8f)
            .flowDelayTicks(30).spreadRange(3)
            .flowSpeed(0.6f)
            .formsSources(false)
            .build());
    }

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
