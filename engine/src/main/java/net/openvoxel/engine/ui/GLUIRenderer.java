package net.openvoxel.engine.ui;

import org.joml.Matrix4f;
import org.lwjgl.stb.STBTTBakedChar;
import org.lwjgl.stb.STBTruetype;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import net.openvoxel.engine.gfx.Gfx;
import net.openvoxel.engine.gfx.GfxMesh;
import net.openvoxel.engine.gfx.GfxProgram;
import net.openvoxel.engine.rendering.Texture;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * Batched 2D UI renderer. Public API is unchanged from the old immediate-
 * mode GL version; internals accumulate vertices into a single dynamic
 * mesh and flush per texture change, so the whole UI maps to Vulkan.
 *
 * Transform stack: the old fixed-function MODELVIEW matrix stack is now
 * a CPU-side Matrix4f applied to vertices as they are added. Callers that
 * used glPushMatrix/glTranslate/glScale (ScaleBox, ScrollBox, MainMenu)
 * use pushMatrix()/translate()/scale()/popMatrix() instead.
 *
 * Mid-pass state changes (scissor, viewport, 3D sub-renders like
 * PlayerPreview) must call flush() first: the batch draws with whatever
 * state is active at flush time.
 */
public class GLUIRenderer {

    private static boolean initialized = false;
    private static int currentWindowW, currentWindowH;
    /** UI space -> physical framebuffer scale (DPI-scaled displays make the
     *  framebuffer bigger than the window). Scissor/viewport take physical
     *  pixels; everything else in UI code is window coordinates. */
    private static float fbScaleX = 1f, fbScaleY = 1f;
    private static final int BITMAP_W = 1536;
    private static final int BITMAP_H = 1536;
    private static final float FONT_SIZE = 18.0f;
    /** Atlas is baked at 3x the draw size so scaled text stays sharp.
     *  All glyph metrics are multiplied by FONT_SCALE at draw time. */
    private static final float BAKE_SIZE = FONT_SIZE * 3f;
    private static final float FONT_SCALE = FONT_SIZE / BAKE_SIZE;
    private static STBTTBakedChar.Buffer cdata;
    private static final int CHAR_START = 32;
    private static final int CHAR_COUNT = 96;
    /** One-shot log guard for the font-missing drawText skip. */
    private static boolean warnedFont;

    // ---- batch state ----
    private static final int FLOATS_PER_VERT = 8; // pos2, uv2, color4
    private static float[] verts = new float[8 * 4096];
    private static int vertCount;
    private static FloatBuffer staging;   // grown on demand
    private static GfxMesh uiMesh;        // dynamic {2,2,4}
    private static GfxProgram uiShader;
    private static long whiteTex;          // 1x1 white: solid fills
    private static long fontTex;            // RGBA glyph atlas
    private static long batchTex = -1;     // texture of the accumulating batch

    // ---- CPU transform stack (was the GL MODELVIEW matrix stack) ----
    private static final Matrix4f modelView = new Matrix4f();
    private static final java.util.ArrayDeque<Matrix4f> mvStack = new java.util.ArrayDeque<>();
    private static final Matrix4f uiProjection = new Matrix4f();
    private static final float[] proj16 = new float[16];


    /** Frees the native font data + textures. Called from engine cleanup. */
    public static void disposeFont() {
        if (cdata != null) {
            cdata.free();
            cdata = null;
        }
        if (fontTex != 0) {
            Gfx.get().deleteTexture(fontTex);
            fontTex = 0;
        }
        initialized = false;
    }

    /** Renderer teardown calls it cleanup(); same thing as disposeFont(). */
    public static void cleanup() {
        disposeFont();
        if (uiMesh != null) { Gfx.get().deleteMesh(uiMesh); uiMesh = null; }
        if (uiShader != null) { Gfx.get().deleteProgram(uiShader); uiShader = null; }
        if (whiteTex != 0) { Gfx.get().deleteTexture(whiteTex); whiteTex = 0; }
        if (staging != null) { MemoryUtil.memFree(staging); staging = null; }
        vertCount = 0;
        batchTex = -1;
        mvStack.clear();
    }

    private static void initializeFont() {
        if (initialized) return;
        try {
            ByteBuffer ttf = createDefaultFontData();
            if (ttf == null || ttf.capacity() == 0) {
                throw new RuntimeException("Failed to load font data");
            }

            ByteBuffer bitmap = MemoryUtil.memAlloc(BITMAP_W * BITMAP_H);
            cdata = STBTTBakedChar.malloc(CHAR_COUNT);

            int result = STBTruetype.stbtt_BakeFontBitmap(ttf, BAKE_SIZE, bitmap, BITMAP_W, BITMAP_H, CHAR_START, cdata);
            if (result <= 0) {
                throw new RuntimeException("Failed to bake font bitmap");
            }

            // The old fixed-function path uploaded the atlas as GL_ALPHA,
            // whose texels are (0,0,0,A) — modulate rendered BLACK glyphs
            // regardless of vertex color. The batched shader multiplies by
            // vertex color, so the coverage byte is replicated into RGB:
            // glyphs come out WHITE, tinted by the per-vertex color. That
            // is a deliberate look change (black-on-dark was near-invisible
            // for chat/HUD); a Vulkan backend must reproduce THIS behavior,
            // not the old GL_ALPHA one.
            ByteBuffer rgba = MemoryUtil.memAlloc(BITMAP_W * BITMAP_H * 4);
            for (int i = 0; i < BITMAP_W * BITMAP_H; i++) {
                byte b = bitmap.get(i);
                rgba.put(b).put(b).put(b).put(b);
            }
            rgba.flip();
            fontTex = Gfx.get().createTextureRGBA(BITMAP_W, BITMAP_H, rgba, false);
            MemoryUtil.memFree(rgba);
            MemoryUtil.memFree(bitmap);
            MemoryUtil.memFree(ttf);

            initialized = true;
        } catch (Exception e) {
            System.err.println("CRITICAL: Failed to initialize font rendering: " + e.getMessage());
            e.printStackTrace();
            System.err.println("Please ensure fonts/DejaVuSans.ttf is on the classpath or a system font is available");
            initialized = true;
        }
    }

    private static void ensureBatchResources() {
        if (uiMesh != null) return;
        Gfx gfx = Gfx.get();
        uiMesh = gfx.createMesh(new int[]{2, 2, 4}, true);

        uiShader = gfx.createProgram(net.openvoxel.engine.rendering.ShaderSources.UI_VERT,
                net.openvoxel.engine.rendering.ShaderSources.UI_FRAG);

        ByteBuffer white = MemoryUtil.memAlloc(4);
        white.put((byte) -1).put((byte) -1).put((byte) -1).put((byte) -1).flip();
        whiteTex = gfx.createTextureRGBA(1, 1, white, false);
        MemoryUtil.memFree(white);
    }

    private static ByteBuffer createDefaultFontData() {
        // Bundled font ships in the jar - works on every OS, no system font needed.
        try (java.io.InputStream is = GLUIRenderer.class.getResourceAsStream("/fonts/DejaVuSans.ttf")) {
            if (is != null) {
                byte[] fontData = is.readAllBytes();
                if (fontData.length > 0) {
                    ByteBuffer buffer = MemoryUtil.memAlloc(fontData.length);
                    buffer.put(fontData);
                    buffer.flip();
                    return buffer;
                }
            }
        } catch (Exception e) {}

        // Fallbacks for older jars / unusual environments.
        String[] systemFontPaths = {
            "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
            "/System/Library/Fonts/Helvetica.ttc",
            "C:\\Windows\\Fonts\\arial.ttf",
            "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf"
        };

        for (String path : systemFontPaths) {
            try {
                java.io.File fontFile = new java.io.File(path);
                if (fontFile.exists()) {
                    byte[] fontData;
                    try (java.io.FileInputStream fis = new java.io.FileInputStream(fontFile)) {
                        fontData = fis.readAllBytes();
                    }
                    if (fontData.length > 0) {
                        ByteBuffer buffer = MemoryUtil.memAlloc(fontData.length);
                        buffer.put(fontData);
                        buffer.flip();
                        return buffer;
                    }
                }
            } catch (Exception e) {}
        }

        throw new RuntimeException("Could not load any TrueType font.");
    }

    // ================= 2D pass lifecycle =================

    public static void setup2DRendering(int windowWidth, int windowHeight) {
        if (!initialized) initializeFont();
        ensureBatchResources();
        currentWindowW = windowWidth;
        currentWindowH = windowHeight;
        long win = UIManager.get().getWindow();
        if (win != 0) {
            int[] fw = new int[1], fh = new int[1];
            org.lwjgl.glfw.GLFW.glfwGetFramebufferSize(win, fw, fh);
            fbScaleX = windowWidth  > 0 ? (float) fw[0] / windowWidth  : 1f;
            fbScaleY = windowHeight > 0 ? (float) fh[0] / windowHeight : 1f;
        } else {
            fbScaleX = fbScaleY = 1f;
        }

        // glOrtho(0, w, h, 0, -1, 1) equivalent.
        uiProjection.setOrtho(0, windowWidth, windowHeight, 0, -1, 1);
        uiProjection.get(proj16);

        // Fresh transform stack for the pass (was glPushMatrix + identity).
        mvStack.clear();
        modelView.identity();

        Gfx gfx = Gfx.get();
        gfx.setDepthTest(false);
        gfx.setBlend(true);
    }

    public static void restore3DRendering() {
        flush();
        Gfx gfx = Gfx.get();
        gfx.setBlend(false);
        gfx.setDepthTest(true);
    }

    // ================= transform stack (was the GL matrix stack) =================

    // Pooled: pushMatrix runs every frame (ScaleBox, scaled text) — the old
    // GL matrix stack was allocation-free, so popped matrices are recycled.
    private static final java.util.ArrayDeque<Matrix4f> mvFree = new java.util.ArrayDeque<>();

    public static void pushMatrix() {
        Matrix4f m = mvFree.poll();
        if (m == null) m = new Matrix4f();
        m.set(modelView);
        mvStack.push(m);
    }

    public static void popMatrix() {
        Matrix4f m = mvStack.poll();
        if (m != null) { modelView.set(m); mvFree.push(m); }
    }
    public static void translate(float x, float y) { modelView.translate(x, y, 0f); }
    public static void scale(float sx, float sy) { modelView.scale(sx, sy, 1f); }

    /** The active UI transform, for callers mapping widget coords to
     *  window coords (ScrollBox scissor, PlayerPreview viewport). */
    public static Matrix4f getModelView() { return modelView; }

    // ================= batching core =================

    /** Draws everything accumulated so far. Must be called before any
     *  mid-pass state change (scissor, viewport, 3D sub-render). */
    public static void flush() {
        if (vertCount == 0) return;
        Gfx gfx = Gfx.get();

        int floatCount = vertCount * FLOATS_PER_VERT;
        if (staging == null || staging.capacity() < floatCount) {
            if (staging != null) MemoryUtil.memFree(staging);
            staging = MemoryUtil.memAllocFloat(floatCount);
        }
        staging.clear();
        staging.put(verts, 0, floatCount).flip();
        gfx.uploadMeshData(uiMesh, staging, floatCount);

        gfx.useProgram(uiShader);
        gfx.uniformMatrix4(uiShader, "uProjection", proj16);
        gfx.uniform1i(uiShader, "uTex", 0);
        gfx.bindTexture(batchTex, 0);
        gfx.drawMesh(uiMesh, false);
        vertCount = 0;
    }

    private static void setBatchTexture(long tex) {
        if (tex != batchTex) {
            flush();
            batchTex = tex;
        }
    }

    private static void ensureCapacity(int extraVerts) {
        if ((vertCount + extraVerts) * FLOATS_PER_VERT > verts.length) {
            verts = java.util.Arrays.copyOf(verts, Math.max(verts.length * 2, (vertCount + extraVerts) * FLOATS_PER_VERT));
        }
    }

    private static void vert(float x, float y, float u, float v,
                            float r, float g, float b, float a) {
        // CPU modelview transform (2D affine part of the matrix).
        // JOML is m<column><row>: translation lives in m30/m31 (NOT m03/m13).
        float tx = modelView.m00() * x + modelView.m10() * y + modelView.m30();
        float ty = modelView.m01() * x + modelView.m11() * y + modelView.m31();
        int i = vertCount * FLOATS_PER_VERT;
        verts[i]     = tx;
        verts[i + 1] = ty;
        verts[i + 2] = u;
        verts[i + 3] = v;
        verts[i + 4] = r;
        verts[i + 5] = g;
        verts[i + 6] = b;
        verts[i + 7] = a;
        vertCount++;
    }

    /** Emits a quad (two triangles) in the GL_QUADS corner order
     *  TL, TR, BR, BL with per-corner UVs and one flat color. */
    private static void quad(float x1, float y1, float u1, float v1,
                            float x2, float y2, float u2, float v2,
                            float x3, float y3, float u3, float v3,
                            float x4, float y4, float u4, float v4,
                            float r, float g, float b, float a) {
        ensureCapacity(6);
        vert(x1, y1, u1, v1, r, g, b, a);
        vert(x2, y2, u2, v2, r, g, b, a);
        vert(x3, y3, u3, v3, r, g, b, a);
        vert(x1, y1, u1, v1, r, g, b, a);
        vert(x3, y3, u3, v3, r, g, b, a);
        vert(x4, y4, u4, v4, r, g, b, a);
    }

    // ================= draw ops (public API unchanged) =================

    public static void drawPanel(float x, float y, float width, float height,
                                   float r, float g, float b, float a) {
        setBatchTexture(whiteTex);
        quad(x, y, 0, 0,  x + width, y, 1, 0,  x + width, y + height, 1, 1,  x, y + height, 0, 1, r, g, b, a);
    }

    /** Draws the currently-bound texture as a full quad (unit texcoords,
     *  v flipped: engine Textures decode with vertical flip for GL).
     *  Contract: the caller must have Texture.bind()-ed what it wants
     *  drawn — this reads Texture.lastBound, it does not bind itself. */
    public static void drawTextured(float x, float y, float width, float height) {
        setBatchTexture(Texture.lastBound != 0 ? Texture.lastBound : whiteTex);
        quad(x, y, 0, 1,  x + width, y, 1, 1,  x + width, y + height, 1, 0,  x, y + height, 0, 0, 1, 1, 1, 1);
    }

    public static void drawRect(float x, float y, float width, float height,
                                 float r, float g, float b, float a) {
        drawPanel(x, y, width, height, r, g, b, a);
    }

    /** Arbitrary quad (used for isometric cube faces). Vertices in order. */
    public static void drawQuad(float x1, float y1, float x2, float y2,
                                float x3, float y3, float x4, float y4,
                                float r, float g, float b, float a) {
        setBatchTexture(whiteTex);
        quad(x1, y1, 0, 0,  x2, y2, 1, 0,  x3, y3, 1, 1,  x4, y4, 0, 1, r, g, b, a);
    }

    /** Vertical gradient fill (top color -> bottom color). */
    public static void drawGradientV(float x, float y, float width, float height,
                                     float tr, float tg, float tb, float ta,
                                     float br, float bg, float bb, float ba) {
        setBatchTexture(whiteTex);
        ensureCapacity(6);
        vert(x, y, 0, 0, tr, tg, tb, ta);
        vert(x + width, y, 1, 0, tr, tg, tb, ta);
        vert(x + width, y + height, 1, 1, br, bg, bb, ba);
        vert(x, y, 0, 0, tr, tg, tb, ta);
        vert(x + width, y + height, 1, 1, br, bg, bb, ba);
        vert(x, y + height, 0, 1, br, bg, bb, ba);
    }

    /** Horizontal gradient fill (left color -> right color). */
    public static void drawGradientH(float x, float y, float width, float height,
                                     float lr, float lg, float lb, float la,
                                     float rr, float rg, float rb, float ra) {
        setBatchTexture(whiteTex);
        ensureCapacity(6);
        vert(x, y, 0, 0, lr, lg, lb, la);
        vert(x, y + height, 0, 1, lr, lg, lb, la);
        vert(x + width, y + height, 1, 1, rr, rg, rb, ra);
        vert(x, y, 0, 0, lr, lg, lb, la);
        vert(x + width, y + height, 1, 1, rr, rg, rb, ra);
        vert(x + width, y, 1, 0, rr, rg, rb, ra);
    }

    /** Single line segment with thickness, as a quad (Vulkan has no wide
     *  lines; the quad renders the same pixels the old path did). */
    public static void drawLine(float x1, float y1, float x2, float y2,
                                float width, float r, float g, float b, float a) {
        setBatchTexture(whiteTex);
        float dx = x2 - x1, dy = y2 - y1;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 1e-6f) return;
        // Perpendicular, half-thickness.
        float px = -dy / len * width * 0.5f;
        float py = dx / len * width * 0.5f;
        quad(x1 - px, y1 - py, 0, 0,  x2 - px, y2 - py, 1, 0,
             x2 + px, y2 + py, 1, 1,  x1 + px, y1 + py, 0, 1, r, g, b, a);
    }

    /** Border as four thin quads centered on the rect edges (matches the
     *  old GL_LINE_LOOP rasterization, and works on Vulkan). */
    public static void drawBorder(float x, float y, float width, float height,
                                    float lineWidth, float r, float g, float b, float a) {
        float hw = lineWidth * 0.5f;
        drawRect(x - hw, y - hw, width + lineWidth, lineWidth, r, g, b, a);              // top
        drawRect(x - hw, y + height - hw, width + lineWidth, lineWidth, r, g, b, a);    // bottom
        drawRect(x - hw, y, lineWidth, height, r, g, b, a);                             // left
        drawRect(x + width - hw, y, lineWidth, height, r, g, b, a);                      // right
    }

    public static void drawText(String text, float x, float y) {
        drawText(text, x, y, 1.0f, 1.0f, 1.0f, 1.0f);
    }

    /** Scaled text: drawn at (x, y) with glyph quads scaled by `scale` via
     *  the CPU transform stack. The 3x-oversampled atlas keeps upscaled
     *  text crisp. */
    public static void drawText(String text, float x, float y, float scale,
                                float r, float g, float b, float a) {
        if (scale == 1.0f) {
            drawText(text, x, y, r, g, b, a);
            return;
        }
        pushMatrix();
        translate(x, y);
        scale(scale, scale);
        drawText(text, 0, 0, r, g, b, a);
        popMatrix();
    }

    public static void drawText(String text, float x, float y, float r, float g, float b, float a) {
        if (text == null || text.isEmpty()) {
            return;
        }

        if (!initialized || fontTex == 0 || cdata == null) {
            // Log once and skip: throwing here aborts the frame mid-pass.
            if (!warnedFont) {
                warnedFont = true;
                System.err.println("GLUIRenderer: font unavailable, text rendering disabled");
            }
            return;
        }

        setBatchTexture(fontTex);

        float xOffset = x;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pCodepoint = stack.mallocInt(1);

            for (int i = 0; i < text.length(); ) {
                i += getCodepoint(text, i, pCodepoint);
                int codepoint = pCodepoint.get(0);

                if (codepoint == '\n') {
                    continue;
                }

                if (codepoint < CHAR_START || codepoint >= CHAR_START + CHAR_COUNT) {
                    continue;
                }

                STBTTBakedChar charData = cdata.get(codepoint - CHAR_START);

                float x0 = xOffset + charData.xoff() * FONT_SCALE;
                float y0 = y + charData.yoff() * FONT_SCALE;
                float x1 = x0 + (charData.x1() - charData.x0()) * FONT_SCALE;
                float y1 = y0 + (charData.y1() - charData.y0()) * FONT_SCALE;

                float s0 = charData.x0() / (float) BITMAP_W;
                float t0 = charData.y0() / (float) BITMAP_H;
                float s1 = charData.x1() / (float) BITMAP_W;
                float t1 = charData.y1() / (float) BITMAP_H;

                quad(x0, y0, s0, t0,  x1, y0, s1, t0,  x1, y1, s1, t1,  x0, y1, s0, t1, r, g, b, a);

                xOffset += charData.xadvance() * FONT_SCALE;
            }
        }
    }

    private static int getCodepoint(String text, int index, IntBuffer cpOut) {
        char c = text.charAt(index);
        cpOut.put(0, c);
        return 1;
    }

    public static float getTextWidth(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }

        if (!initialized || fontTex == 0 || cdata == null) {
            return text.length() * 8; // Fallback estimate
        }

        float width = 0;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < CHAR_START || c >= CHAR_START + CHAR_COUNT) {
                continue;
            }

            STBTTBakedChar charData = cdata.get(c - CHAR_START);
            width += charData.xadvance() * FONT_SCALE;
        }

        return width;
    }

    public static float getFontHeight() {
        return FONT_SIZE;
    }

    /** Window size of the active 2D pass (ScrollBox scissor mapping). */
    public static int getWindowWidth() { return currentWindowW; }
    public static int getWindowHeight() { return currentWindowH; }
    /** Window->framebuffer scale for physical-pixel GL state (scissor,
     *  viewport). 1.0 on standard displays, e.g. 1.25 at 125% DPI. */
    public static float getFbScaleX() { return fbScaleX; }
    public static float getFbScaleY() { return fbScaleY; }

    public static void drawButton(float x, float y, float width, float height, String text,
                                    float bgR, float bgG, float bgB, float bgA) {
        drawPanel(x, y, width, height, bgR, bgG, bgB, bgA);

        drawBorder(x, y, width, height, 1f, 0.8f, 0.8f, 0.8f, 1.0f);

        float textWidth = getTextWidth(text);
        float textHeight = getFontHeight();
        float textX = x + (width - textWidth) / 2;
        float textY = y + (height - textHeight) / 2 + textHeight * 0.75f;
        drawText(text, textX, textY);
    }

    public static boolean isPointInRect(float pointX, float pointY,
                                        float rectX, float rectY,
                                        float rectWidth, float rectHeight) {
        return pointX >= rectX && pointX <= rectX + rectWidth &&
               pointY >= rectY && pointY <= rectY + rectHeight;
    }

    /**
     * Draw a textured quad using the provided Texture object.
     */
    public static void drawTexture(Texture tex, float x, float y, float width, float height) {
        if (tex == null) return;
        tex.bind(); // uploads pending pixels if needed
        setBatchTexture(tex.handle());
        quad(x, y, 0, 1,  x + width, y, 1, 1,  x + width, y + height, 1, 0,  x, y + height, 0, 0, 1, 1, 1, 1);
    }

    /** Tinted variant of drawTexture — the texture is multiplied by the
     *  given color (item color-tints, dyed icons). */
    public static void drawTexture(Texture tex, float x, float y, float width, float height,
                                   float r, float g, float b, float a) {
        if (tex == null) return;
        tex.bind();
        setBatchTexture(tex.handle());
        quad(x, y, 0, 1,  x + width, y, 1, 1,  x + width, y + height, 1, 0,  x, y + height, 0, 0, r, g, b, a);
    }

    /** Textured arbitrary quad (4 corners, per-corner UV, flat shade).
     *  Used by the isometric block-icon renderer. Corners c0..c3. */
    public static void drawTexturedQuad(Texture tex,
            float x1, float y1, float x2, float y2,
            float x3, float y3, float x4, float y4,
            float u1, float v1, float u2, float v2,
            float u3, float v3, float u4, float v4,
            float shade) {
        if (tex == null) return;
        tex.bind();
        setBatchTexture(tex.handle());
        quad(x1, y1, u1, v1,  x2, y2, u2, v2,  x3, y3, u3, v3,  x4, y4, u4, v4, shade, shade, shade, 1f);
    }
}
