package net.openvoxel.engine.rendering;

import net.openvoxel.engine.gfx.Gfx;
import net.openvoxel.engine.gfx.VulkanGfx;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;

/** Backend-specific depth target. No changes to world meshes or default framebuffer. */
final class SunShadowMap {
    private int framebuffer, depth, resolution;
    private final int[] viewport = new int[4], scissor = new int[4];
    private int oldDraw, oldRead;
    private boolean oldScissor, oldCull, oldDepth;

    int resolution() { return resolution; }
    boolean ensure(int requested) {
        if (Gfx.get() instanceof VulkanGfx) {
            if (((VulkanGfx) Gfx.get()).ensureSunShadow(requested)) { resolution = requested; return true; }
            resolution = 0;
            return false;
        }
        if (framebuffer != 0 && resolution == requested) return true;
        dispose();
        Gfx gfx = Gfx.get();
        int oldDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int oldRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        if (requested > GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE)) return false;
        depth = GL11.glGenTextures();
        gfx.bindTexture(depth, 1);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL14.GL_DEPTH_COMPONENT24,
                requested, requested, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_UNSIGNED_INT, (java.nio.ByteBuffer)null);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        // Compare before interpolation (hardware PCF), never interpolate
        // stored depths themselves. Smooth bilinear visibility removes the
        // old quarter-intensity steps on alpha-cutout foliage shadows.
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL14.GL_TEXTURE_COMPARE_MODE, GL30.GL_COMPARE_REF_TO_TEXTURE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL14.GL_TEXTURE_COMPARE_FUNC, GL11.GL_LEQUAL);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL13.GL_CLAMP_TO_BORDER);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL13.GL_CLAMP_TO_BORDER);
        GL11.glTexParameterfv(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_BORDER_COLOR, new float[]{1,1,1,1});
        framebuffer = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
                GL11.GL_TEXTURE_2D, depth, 0);
        GL11.glDrawBuffer(GL11.GL_NONE);
        GL11.glReadBuffer(GL11.GL_NONE);
        boolean complete = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) == GL30.GL_FRAMEBUFFER_COMPLETE;
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, oldDraw);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, oldRead);
        // The texture will be sampled only after we're done writing it.
        gfx.bindTexture(0, 1);
        gfx.bindTexture(0, 0);
        if (!complete) { dispose(); return false; }
        resolution = requested;
        return true;
    }

    void begin() {
        Gfx gfx = Gfx.get();
        if (gfx instanceof VulkanGfx) { ((VulkanGfx) gfx).beginSunShadow(); return; }
        gfx.getViewport(viewport);
        oldScissor = gfx.isScissorEnabled();
        if (oldScissor) gfx.getScissorBox(scissor);
        oldCull = gfx.isCullFaceEnabled();
        oldDepth = gfx.isDepthTestEnabled();
        oldDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        oldRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        gfx.bindTexture(0, 1);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        gfx.viewport(0, 0, resolution, resolution);
        gfx.setScissor(false, 0, 0, 0, 0);
        gfx.setDepthTest(true);
        gfx.setDepthMask(true);
        gfx.setDepthFuncLessOrEqual(false);
        gfx.setBlend(false);
        gfx.setCullFace(true);
        gfx.setPolygonOffset(1.5f, true);
        gfx.clear(false, true);
    }

    void finish() {
        Gfx gfx = Gfx.get();
        if (gfx instanceof VulkanGfx) { ((VulkanGfx) gfx).endSunShadow(); return; }
        gfx.setPolygonOffset(0f, false);
        gfx.setCullFace(oldCull);
        gfx.setDepthTest(oldDepth);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, oldDraw);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, oldRead);
        gfx.viewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        if (oldScissor) gfx.setScissor(true, scissor[0], scissor[1], scissor[2], scissor[3]);
    }

    void bind() {
        if (Gfx.get() instanceof VulkanGfx) ((VulkanGfx) Gfx.get()).bindSunShadow();
        else Gfx.get().bindTexture(depth, 1);
    }
    void dispose() {
        if (Gfx.get() instanceof VulkanGfx) { ((VulkanGfx) Gfx.get()).disposeSunShadow(); resolution = 0; return; }
        if (framebuffer != 0) GL30.glDeleteFramebuffers(framebuffer);
        if (depth != 0) Gfx.get().deleteTexture(depth);
        framebuffer = depth = resolution = 0;
    }
}
