package net.openvoxel.engine.gfx;

import net.openvoxel.engine.Settings;
import org.lwjgl.glfw.GLFW;

/**
 * Creates the rendering backend at boot from the user's setting
 * ("opengl" | "vulkan"). The Vulkan probe runs here, BEFORE the GLFW
 * window is created, because a Vulkan window must be created without a
 * GL context (CLIENT_API = NO_API); which would make a GL fallback
 * impossible. Probe failure → plain GL window, as before.
 */
public final class GfxFactory {
    private static volatile Gfx active;
    private static VulkanGfx.Probe vulkanProbe;

    public static Gfx active() {
        Gfx g = active;
        if (g == null) {
            // Never constructed (tests/tools before engine init): behave
            // like the old direct-GL code paths would; a no-op backend is
            // worse than failing loudly, so throw.
            throw new IllegalStateException("Gfx backend not created yet; call GfxFactory.create() at boot");
        }
        return g;
    }

    /** GLFW window hints for the selected backend. Called BEFORE
     *  glfwCreateWindow; surface/context needs differ per backend:
     *  OpenGL uses GLFW's defaults (a GL context), Vulkan needs
     *  CLIENT_API = NO_API (the backend creates a VkSurfaceKHR from the
     *  raw window handle instead). */
    public static void configureWindowHints() {
        if ("vulkan".equals(Settings.get().renderer)) {
            vulkanProbe = VulkanGfx.probe();
            if (vulkanProbe != null) {
                GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_NO_API);
                System.out.println("[gfx] Vulkan probe OK; window created without GL context");
            } else {
                System.out.println("[gfx] Vulkan unavailable; falling back to OpenGL");
            }
        }
        if (vulkanProbe == null) {
            GLFW.glfwWindowHint(GLFW.GLFW_SAMPLES, Settings.get().antiAliasingSamples);
        }
    }

    /** True when the window must carry a GL context (Vulkan creates its
     *  own surface instead). Checked after glfwCreateWindow, before
     *  makeContextCurrent/createCapabilities/swapInterval. */
    public static boolean needsGlContext() {
        return vulkanProbe == null;
    }

    /** Creates the backend. The window handle is required for present
     *  (endFrame) and Vulkan surface creation. */
    public static Gfx create(long window) {
        if (active != null) return active;
        if (vulkanProbe != null) {
            try {
                active = new VulkanGfx(vulkanProbe, window);
            } catch (Throwable t) {
                // No GL context on this window; a fallback is impossible.
                throw new RuntimeException("Vulkan backend init failed", t);
            }
        } else {
            active = new OpenGLGfx(window);
        }
        System.out.println("[gfx] backend: " + active.backendName());
        return active;
    }

    /** Releases the backend before the window is destroyed (Vulkan owns
     *  device objects that outlive GL-style teardown). */
    public static void disposeActive() {
        Gfx g = active;
        if (g != null) g.dispose();
    }
}
