package engine.character;

import java.util.ArrayList;
import java.util.List;

/**
 * Accumulates boxes into a ModelData. Shared by the default debug model and
 * the .bbmodel importer so both go through the exact same UV face mapping
 * (classic box-UV layout, verified in-game; side faces u-mirrored).
 *
 * Coordinates: cubes in model units (16u = 1 block, feet at y=0, front -z).
 * UVs in texture pixels; normalized against the actual texture size.
 */
final class ModelBuilder {
    private final int texW, texH;
    private final float scale; // texture px per model unit
    private final List<Float> verts = new ArrayList<>();
    private final List<ModelData.Part> parts = new ArrayList<>();
    private String partName = "";
    private float pivotX, pivotY, pivotZ;
    private int partStart;
    private boolean partOpen = false;

    ModelBuilder(int texW, int texH, float pxPerUnit) {
        this.texW = texW; this.texH = texH; this.scale = pxPerUnit;
    }

    void beginPart(String name, float px, float py, float pz) {
        closePart();
        this.partName = name;
        this.pivotX = px; this.pivotY = py; this.pivotZ = pz;
        this.partStart = verts.size() / 5;
        this.partOpen = true;
    }

    private void closePart() {
        if (!partOpen) return;
        parts.add(new ModelData.Part(ModelData.normalizeName(partName),
                pivotX, pivotY, pivotZ, partStart, verts.size() / 5 - partStart));
        partOpen = false;
    }

    /** Cube bounds in units, uv_offset in texture pixels. */
    void box(float x0, float y0, float z0, float x1, float y1, float z1, float uvU, float uvV) {
        box(x0, y0, z0, x1, y1, z1, uvU, uvV, 0f);
    }

    /** Same, with inflate: geometry grows symmetrically about the cube while
     *  UVs stay fixed — this is how MC skin overlay cubes work (hat is
     *  9x9x9 geometry reading 8x8x8 UVs) and how BlockBench's inflate field
     *  is defined. Ignoring it makes overlay cubes z-fight the base layer. */
    void box(float x0, float y0, float z0, float x1, float y1, float z1,
             float uvU, float uvV, float inflate) {
        float w = (x1 - x0) * scale, h = (y1 - y0) * scale, d = (z1 - z0) * scale;
        x0 -= inflate; y0 -= inflate; z0 -= inflate;
        x1 += inflate; y1 += inflate; z1 += inflate;
        float ax0 = x0 / 16f, ay0 = y0 / 16f, az0 = z0 / 16f;
        float ax1 = x1 / 16f, ay1 = y1 / 16f, az1 = z1 / 16f;

        face(ax0, ay1, az0, ax1, ay1, az1, uvU + d,         uvV,     w, d, 0); // top
        face(ax0, ay0, az0, ax1, ay0, az1, uvU + d + w,     uvV,     w, d, 0); // bottom
        face(ax0, ay0, az0, ax1, ay1, az0, uvU + d,         uvV + d, w, h, 1); // front (-z)
        face(ax0, ay0, az1, ax1, ay1, az1, uvU + 2 * d + w, uvV + d, w, h, 1); // back (+z)
        face(ax0, ay0, az0, ax0, ay1, az1, uvU,             uvV + d, d, h, 2); // right (-x)
        face(ax1, ay0, az0, ax1, ay1, az1, uvU + d + w,     uvV + d, d, h, 2); // left (+x)
    }

    ModelData build() {
        closePart();
        float[] v = new float[verts.size()];
        for (int i = 0; i < v.length; i++) v[i] = verts.get(i);
        return new ModelData(v, parts, texW, texH);
    }

    /** One face as two triangles. axis 0 = y const, 1 = z const, 2 = x const. */
    private void face(float x0, float y0, float z0, float x1, float y1, float z1,
                      float u, float vv, float w, float h, int axis) {
        // STB flips vertically on load: GL v for image row r (top=0) is
        // (texH - r) / texH.
        float u0 = u / texW, u1 = (u + w) / texW;
        float v0 = (texH - vv) / texH, v1 = (texH - vv - h) / texH;
        // Side (x-const) faces read mirrored otherwise — verified in-game.
        if (axis == 2) { float t = u0; u0 = u1; u1 = t; }

        float[][] c;
        switch (axis) {
            case 0:
                c = new float[][]{{x0, y0, z0}, {x1, y0, z0}, {x1, y0, z1}, {x0, y0, z1}};
                break;
            case 1:
                c = new float[][]{{x0, y0, z0}, {x1, y0, z0}, {x1, y1, z0}, {x0, y1, z0}};
                break;
            default:
                c = new float[][]{{x0, y0, z0}, {x0, y0, z1}, {x0, y1, z1}, {x0, y1, z0}};
                break;
        }
        // c[0]=bottom-left, c[1]=bottom-right, c[2]=top-right, c[3]=top-left
        vert(c[3], u0, v0);
        vert(c[0], u0, v1);
        vert(c[1], u1, v1);
        vert(c[3], u0, v0);
        vert(c[1], u1, v1);
        vert(c[2], u1, v0);
    }

    private void vert(float[] p, float u, float vv) {
        verts.add(p[0]); verts.add(p[1]); verts.add(p[2]); verts.add(u); verts.add(vv);
    }
}
