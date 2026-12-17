package net.openvoxel.engine.character;

import java.util.ArrayList;
import java.util.List;

public final class ModelData {
    public static final class Part {
        public final String name;
        public final String uuid;
        public final float px, py, pz;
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

    public static final int STRIDE = 6;

    ModelData(float[] vertices, List<Part> parts, int texWidth, int texHeight) {
        this.vertices = vertices;
        this.parts = parts;
        this.texWidth = texWidth;
        this.texHeight = texHeight;
    }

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
