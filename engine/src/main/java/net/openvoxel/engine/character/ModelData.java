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
    public final float minX, minY, minZ, maxX, maxY, maxZ;
    public final float bodyMinX, bodyMinY, bodyMinZ, bodyMaxX, bodyMaxY, bodyMaxZ;
    public static final int STRIDE = 6;

    ModelData(float[] vertices, List<Part> parts, int texWidth, int texHeight) {
        this.vertices = vertices;
        this.parts = parts;
        this.texWidth = texWidth;
        this.texHeight = texHeight;
        float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, z0 = Float.MAX_VALUE;
        float x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE, z1 = -Float.MAX_VALUE;
        for (int i = 0; i + STRIDE <= vertices.length; i += STRIDE) {
            float x = vertices[i], y = vertices[i + 1], z = vertices[i + 2];
            if (x < x0) x0 = x; if (x > x1) x1 = x;
            if (y < y0) y0 = y; if (y > y1) y1 = y;
            if (z < z0) z0 = z; if (z > z1) z1 = z;
        }
        if (x0 > x1) { x0 = y0 = z0 = x1 = y1 = z1 = 0f; }
        this.minX = x0; this.minY = y0; this.minZ = z0;
        this.maxX = x1; this.maxY = y1; this.maxZ = z1;

        float[] col = columnBounds(vertices, parts, 0f, 0f);
        if (col == null) col = columnBounds(vertices, parts, (x0 + x1) * 0.5f, (z0 + z1) * 0.5f);
        if (col == null) col = new float[]{ x0, y0, z0, x1, y1, z1 };
        float bx0 = col[0], by0 = col[1], bz0 = col[2], bx1 = col[3], by1 = col[4], bz1 = col[5];
        this.bodyMinX = bx0; this.bodyMinY = by0; this.bodyMinZ = bz0;
        this.bodyMaxX = bx1; this.bodyMaxY = by1; this.bodyMaxZ = bz1;
    }

    private static float[] columnBounds(float[] vertices, List<Part> parts, float ax, float az) {
        float bx0 = Float.MAX_VALUE, by0 = Float.MAX_VALUE, bz0 = Float.MAX_VALUE;
        float bx1 = -Float.MAX_VALUE, by1 = -Float.MAX_VALUE, bz1 = -Float.MAX_VALUE;
        boolean any = false;
        for (Part p : parts) {
            float px0 = Float.MAX_VALUE, py0 = Float.MAX_VALUE, pz0 = Float.MAX_VALUE;
            float px1 = -Float.MAX_VALUE, py1 = -Float.MAX_VALUE, pz1 = -Float.MAX_VALUE;
            int start = p.startVertex * STRIDE;
            int end = Math.min(vertices.length, (p.startVertex + p.vertexCount) * STRIDE);
            for (int i = start; i + STRIDE <= end; i += STRIDE) {
                float x = vertices[i], y = vertices[i + 1], z = vertices[i + 2];
                if (x < px0) px0 = x; if (x > px1) px1 = x;
                if (y < py0) py0 = y; if (y > py1) py1 = y;
                if (z < pz0) pz0 = z; if (z > pz1) pz1 = z;
            }
            if (px0 > px1) continue;
            if (px0 - 1e-4f <= ax && px1 + 1e-4f >= ax
                    && pz0 - 1e-4f <= az && pz1 + 1e-4f >= az) {
                any = true;
                if (px0 < bx0) bx0 = px0; if (px1 > bx1) bx1 = px1;
                if (py0 < by0) by0 = py0; if (py1 > by1) by1 = py1;
                if (pz0 < bz0) bz0 = pz0; if (pz1 > bz1) bz1 = pz1;
            }
        }
        return any ? new float[]{ bx0, by0, bz0, bx1, by1, bz1 } : null;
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
