package net.openvoxel.engine.character;

import java.util.ArrayList;
import java.util.List;

/**
 * A baked player/custom model: interleaved vertices (x,y,z,u,v,shade) plus a list
 * of named parts with pivots and draw ranges. Produced by PlayerModel
 * (default debug model) or CustomModel (.bbmodel import). The renderer
 * animates parts by normalized name (head/torso/arm_l/arm_r/leg_l/leg_r);
 * everything else renders static.
 */
public final class ModelData {
    public static final class Part {
        public final String name; // normalized: lowercase, spaces -> _
        /** BlockBench group uuid (custom models) — binds animation tracks. Null for the default model. */
        public final String uuid;
        public final float px, py, pz; // pivot, block units, relative to feet
        public final int startVertex, vertexCount;

        Part(String name, String uuid, float px, float py, float pz, int startVertex, int vertexCount) {
            this.name = name;
            this.uuid = uuid;
            this.px = px; this.py = py; this.pz = pz;
            this.startVertex = startVertex;
            this.vertexCount = vertexCount;
        }
    }

    public final float[] vertices;
    public final List<Part> parts;
    public final int texWidth, texHeight;

    /** Interleaved vertex stride in floats. */
    public static final int STRIDE = 6;

    ModelData(float[] vertices, List<Part> parts, int texWidth, int texHeight) {
        this.vertices = vertices;
        this.parts = parts;
        this.texWidth = texWidth;
        this.texHeight = texHeight;
    }

    /** Normalizes a group name for animation binding. */
    public static String normalizeName(String raw) {
        if (raw == null) return "";
        String n = raw.trim().toLowerCase().replace(' ', '_');
        switch (n) {
            case "body": return "torso";
            case "left_arm": return "arm_l";
            case "right_arm": return "arm_r";
            case "left_leg": return "leg_l";
            case "right_leg": return "leg_r";
            default: return n;
        }
    }
}
