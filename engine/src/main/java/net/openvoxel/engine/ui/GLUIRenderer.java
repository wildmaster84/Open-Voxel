package net.openvoxel.engine.ui;

import org.lwjgl.opengl.GL11;
import org.lwjgl.stb.STBTTBakedChar;
import org.lwjgl.stb.STBTruetype;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import net.openvoxel.engine.rendering.Texture;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

public class GLUIRenderer {
    
    private static boolean initialized = false;
    private static int fontTextureId = -1;
    private static int currentWindowW, currentWindowH;
    private static final int BITMAP_W = 1536;
    private static final int BITMAP_H = 1536;
    private static final float FONT_SIZE = 18.0f;
    /** Atlas is baked at 3x the draw size so GL-scaled text (ScaleBox) stays
     *  sharp: LINEAR-filtering an oversampled glyph beats interpolating a
     *  1x one. All glyph metrics are multiplied by FONT_SCALE at draw time. */
    private static final float BAKE_SIZE = FONT_SIZE * 3f;
    private static final float FONT_SCALE = FONT_SIZE / BAKE_SIZE;
    private static STBTTBakedChar.Buffer cdata;
    private static final int CHAR_START = 32;
    private static final int CHAR_COUNT = 96;
    /** One-shot log guard for the font-missing drawText skip. */
    private static boolean warnedFont;

    /** Frees the native font data + GL texture. Called once from engine
     *  cleanup; without it the debug allocator reports cdata as leaked. */
    public static void disposeFont() {
        if (cdata != null) {
            cdata.free();
            cdata = null;
        }
        if (fontTextureId != -1) {
            GL11.glDeleteTextures(fontTextureId);
            fontTextureId = -1;
        }
        initialized = false;
    }
    
    private static void initializeFont() {
        if (initialized) {
            return;
        }
        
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
            
            fontTextureId = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, fontTextureId);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_ALPHA, BITMAP_W, BITMAP_H, 0, 
                            GL11.GL_ALPHA, GL11.GL_UNSIGNED_BYTE, bitmap);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            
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
    
    public static void setup2DRendering(int windowWidth, int windowHeight) {
        // Initialize font system if needed
        if (!initialized) {
            initializeFont();
        }
        currentWindowW = windowWidth;
        currentWindowH = windowHeight;
        
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, windowWidth, windowHeight, 0, -1, 1);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    }
    
    public static void restore3DRendering() {
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
    }

    public static void drawPanel(float x, float y, float width, float height, 
                                   float r, float g, float b, float a) {
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(r, g, b, a);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2f(x, y);
        GL11.glVertex2f(x + width, y);
        GL11.glVertex2f(x + width, y + height);
        GL11.glVertex2f(x, y + height);
        GL11.glEnd();
        
        GL11.glEnable(GL11.GL_TEXTURE_2D);
    }

    /** Draws the currently-bound texture as a full quad (unit texcoords,
     *  v flipped: engine Textures decode with vertical flip for GL).
     *  Caller binds the texture first. */
    public static void drawTextured(float x, float y, float width, float height) {
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(0f, 1f); GL11.glVertex2f(x, y);
        GL11.glTexCoord2f(1f, 1f); GL11.glVertex2f(x + width, y);
        GL11.glTexCoord2f(1f, 0f); GL11.glVertex2f(x + width, y + height);
        GL11.glTexCoord2f(0f, 0f); GL11.glVertex2f(x, y + height);
        GL11.glEnd();
    }

    public static void drawRect(float x, float y, float width, float height,
                                 float r, float g, float b, float a) {
        drawPanel(x, y, width, height, r, g, b, a);
    }

    /** Arbitrary quad (used for isometric cube faces). Vertices in order. */
    public static void drawQuad(float x1, float y1, float x2, float y2,
                                float x3, float y3, float x4, float y4,
                                float r, float g, float b, float a) {
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(r, g, b, a);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2f(x1, y1);
        GL11.glVertex2f(x2, y2);
        GL11.glVertex2f(x3, y3);
        GL11.glVertex2f(x4, y4);
        GL11.glEnd();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
    }

    /** Vertical gradient fill (top color -> bottom color). */
    public static void drawGradientV(float x, float y, float width, float height,
                                     float tr, float tg, float tb, float ta,
                                     float br, float bg, float bb, float ba) {
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glColor4f(tr, tg, tb, ta);
        GL11.glVertex2f(x, y);
        GL11.glVertex2f(x + width, y);
        GL11.glColor4f(br, bg, bb, ba);
        GL11.glVertex2f(x + width, y + height);
        GL11.glVertex2f(x, y + height);
        GL11.glEnd();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
    }

    /** Horizontal gradient fill (left color -> right color). */
    public static void drawGradientH(float x, float y, float width, float height,
                                     float lr, float lg, float lb, float la,
                                     float rr, float rg, float rb, float ra) {
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glColor4f(lr, lg, lb, la);
        GL11.glVertex2f(x, y);
        GL11.glVertex2f(x, y + height);
        GL11.glColor4f(rr, rg, rb, ra);
        GL11.glVertex2f(x + width, y + height);
        GL11.glVertex2f(x + width, y);
        GL11.glEnd();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
    }

    /** Single line segment with alpha (used by network-style backdrops). */
    public static void drawLine(float x1, float y1, float x2, float y2,
                                float width, float r, float g, float b, float a) {
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(r, g, b, a);
        GL11.glLineWidth(width);
        GL11.glBegin(GL11.GL_LINES);
        GL11.glVertex2f(x1, y1);
        GL11.glVertex2f(x2, y2);
        GL11.glEnd();
        GL11.glLineWidth(1.0f);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
    }

    public static void drawBorder(float x, float y, float width, float height,
                                    float lineWidth, float r, float g, float b, float a) {
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(r, g, b, a);
        GL11.glLineWidth(lineWidth);
        
        GL11.glBegin(GL11.GL_LINE_LOOP);
        GL11.glVertex2f(x, y);
        GL11.glVertex2f(x + width, y);
        GL11.glVertex2f(x + width, y + height);
        GL11.glVertex2f(x, y + height);
        GL11.glEnd();
        
        GL11.glLineWidth(1.0f);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
    }

    public static void drawText(String text, float x, float y) {
        drawText(text, x, y, 1.0f, 1.0f, 1.0f, 1.0f);
    }
    
    /** Scaled text: drawn at (x, y) with glyph quads scaled by `scale` via a
     *  GL transform. The 3x-oversampled atlas keeps upscaled text crisp. */
    public static void drawText(String text, float x, float y, float scale,
                                float r, float g, float b, float a) {
        if (scale == 1.0f) {
            drawText(text, x, y, r, g, b, a);
            return;
        }
        GL11.glPushMatrix();
        GL11.glTranslatef(x, y, 0f);
        GL11.glScalef(scale, scale, 1f);
        drawText(text, 0, 0, r, g, b, a);
        GL11.glPopMatrix();
    }

    public static void drawText(String text, float x, float y, float r, float g, float b, float a) {
        if (text == null || text.isEmpty()) {
            return;
        }
        
        if (!initialized || fontTextureId == -1 || cdata == null) {
            // Log once and skip: throwing here aborts the frame mid-pass and
            // leaks the matrices pushed by setup2DRendering/drawText(scale).
            if (!warnedFont) {
                warnedFont = true;
                System.err.println("GLUIRenderer: font unavailable, text rendering disabled");
            }
            return;
        }
        
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, fontTextureId);
        
        GL11.glColor4f(r, g, b, a);
        GL11.glBegin(GL11.GL_QUADS);
        
        float xOffset = x;
        
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pCodepoint = stack.mallocInt(1);
            
            for (int i = 0; i < text.length(); ) {
                i += getCodepoint(text, i, pCodepoint);
                int codepoint = pCodepoint.get(0);
                
                if (codepoint == '\n') {
                    // Handle newlines if needed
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
                
                GL11.glTexCoord2f(s0, t0);
                GL11.glVertex2f(x0, y0);
                
                GL11.glTexCoord2f(s1, t0);
                GL11.glVertex2f(x1, y0);
                
                GL11.glTexCoord2f(s1, t1);
                GL11.glVertex2f(x1, y1);
                
                GL11.glTexCoord2f(s0, t1);
                GL11.glVertex2f(x0, y1);
                
                xOffset += charData.xadvance() * FONT_SCALE;
            }
        }
        
        GL11.glEnd();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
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
        
        if (!initialized || fontTextureId == -1 || cdata == null) {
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
    
    public static void drawButton(float x, float y, float width, float height, String text,
                                    float bgR, float bgG, float bgB, float bgA) {
        drawPanel(x, y, width, height, bgR, bgG, bgB, bgA);
        
        drawBorder(x, y, width, height, 2.0f, 0.8f, 0.8f, 0.8f, 1.0f);
        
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
     * The Texture class in the renderer exposes bind()/unbind() (we use bind()); this function
     * will bind the texture and draw a quad with texture coords 0..1.
     */
    public static void drawTexture(Texture tex, float x, float y, float width, float height) {
        if (tex == null) return;
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        tex.bind();
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glBegin(GL11.GL_QUADS);
        // top-left
        GL11.glTexCoord2f(0f, 1f);
        GL11.glVertex2f(x, y);
        // top-right
        GL11.glTexCoord2f(1f, 1f);
        GL11.glVertex2f(x + width, y);
        // bottom-right
        GL11.glTexCoord2f(1f, 0f);
        GL11.glVertex2f(x + width, y + height);
        // bottom-left
        GL11.glTexCoord2f(0f, 0f);
        GL11.glVertex2f(x, y + height);
        GL11.glEnd();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
    }

    /** Tinted variant of drawTexture — the texture is multiplied by the
     *  given color (item color-tints, dyed icons). */
    public static void drawTexture(Texture tex, float x, float y, float width, float height,
                                   float r, float g, float b, float a) {
        if (tex == null) return;
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        tex.bind();
        GL11.glColor4f(r, g, b, a);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(0f, 1f);
        GL11.glVertex2f(x, y);
        GL11.glTexCoord2f(1f, 1f);
        GL11.glVertex2f(x + width, y);
        GL11.glTexCoord2f(1f, 0f);
        GL11.glVertex2f(x + width, y + height);
        GL11.glTexCoord2f(0f, 0f);
        GL11.glVertex2f(x, y + height);
        GL11.glEnd();
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
    }

    /** Textured arbitrary quad (4 corners, per-corner UV, flat shade).
     *  Used by the isometric block-icon renderer — drawTexture only does
     *  axis-aligned rectangles. Corners in winding order c0..c3. */
    public static void drawTexturedQuad(Texture tex,
            float x1, float y1, float x2, float y2,
            float x3, float y3, float x4, float y4,
            float u1, float v1, float u2, float v2,
            float u3, float v3, float u4, float v4,
            float shade) {
        if (tex == null) return;
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        tex.bind();
        GL11.glColor4f(shade, shade, shade, 1f);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(u1, v1); GL11.glVertex2f(x1, y1);
        GL11.glTexCoord2f(u2, v2); GL11.glVertex2f(x2, y2);
        GL11.glTexCoord2f(u3, v3); GL11.glVertex2f(x3, y3);
        GL11.glTexCoord2f(u4, v4); GL11.glVertex2f(x4, y4);
        GL11.glEnd();
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
    }

    /** Renderer teardown calls it cleanup(); same thing as disposeFont(). */
    public static void cleanup() {
        disposeFont();
    }
}
