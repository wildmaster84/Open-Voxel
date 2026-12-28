package net.openvoxel.builder;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.UIManager;
import net.openvoxel.engine.gfx.GfxFactory;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.Callback;

/**
 * Standalone host for the UI builder: a GLFW window, a GL context, and the
 * engine's own UIManager/Screen/input wiring -- the builder IS an engine
 * app, so everything on screen is the real UI system.
 */
public final class BuilderMain {

    private long window;
    private static String openOnBoot;

    public static void main(String[] args) {
        if (args.length > 0) openOnBoot = args[0];
        new BuilderMain().run();
    }

    private void run() {
        GLFWErrorCallback.createPrint(System.err).set();
        if (!GLFW.glfwInit()) throw new IllegalStateException("glfwInit failed");

        // Same profile as the game: default hints (compatibility), resizable.
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_RESIZABLE, GLFW.GLFW_TRUE);
        window = GLFW.glfwCreateWindow(1600, 950, "OpenVoxel UI Builder", 0, 0);
        if (window == 0) throw new IllegalStateException("glfwCreateWindow failed");

        GLFW.glfwMakeContextCurrent(window);
        GL.createCapabilities();
        GLFW.glfwSwapInterval(1);

        // The engine's UI now renders through the Gfx backend abstraction
        // (GLUIRenderer -> Gfx.get()). The builder is GL-only, so no probe /
        // window-hint dance: creating the backend here picks OpenGLGfx.
        GfxFactory.create(window);

        UIManager.get().setWindow(window);
        // Initialize the font/batch BEFORE the first build(): layout math
        // (getTextWidth) otherwise measures with the 8px/char fallback and
        // captions/buttons come out sized for the wrong font.
        GLUIRenderer.setup2DRendering(1600, 950);
        installInput();
        DesignerScreen designer = new DesignerScreen(1600, 950);
        UIManager.get().openGUI(designer);
        // optional: open a project straight from the command line
        if (openOnBoot != null) designer.loadProject(openOnBoot);

        long last = System.nanoTime();
        while (!GLFW.glfwWindowShouldClose(window)) {
            long now = System.nanoTime();
            long deltaMs = (now - last) / 1_000_000L;
            last = now;

            GLFW.glfwPollEvents();
            UIManager.get().tick(deltaMs);

            GL11.glClearColor(Theme.BG[0], Theme.BG[1], Theme.BG[2], 1f);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
            UIManager.get().render();
            GLFW.glfwSwapBuffers(window);
        }

        freeCallback(GLFW.glfwSetFramebufferSizeCallback(window, null));
        freeCallback(GLFW.glfwSetMouseButtonCallback(window, null));
        freeCallback(GLFW.glfwSetKeyCallback(window, null));
        freeCallback(GLFW.glfwSetCharCallback(window, null));
        freeCallback(GLFW.glfwSetScrollCallback(window, null));
        GLUIRenderer.disposeFont();
        GLFW.glfwDestroyWindow(window);
        GLFW.glfwTerminate();
    }

    private void installInput() {
        GLFW.glfwSetFramebufferSizeCallback(window, (win, w, h) -> {
            GL11.glViewport(0, 0, w, h);
            // Keep the Gfx viewport cache in sync: PlayerPreview (and any other
            // widget that saves/restores the viewport) reads it back, and a
            // stale cache restores the STARTUP size after every resize.
            try {
                net.openvoxel.engine.gfx.Gfx.get().viewport(0, 0, w, h);
            } catch (RuntimeException ignored) {
                // backend not created yet (callback during window setup)
            }
        });
        GLFW.glfwSetMouseButtonCallback(window, (win, button, action, mods) -> {
            if (action == GLFW.GLFW_PRESS && UIManager.get().hasActiveGUIs()) {
                double[] cx = new double[1], cy = new double[1];
                GLFW.glfwGetCursorPos(win, cx, cy);
                UIManager.get().onMouseClick((int) cx[0], (int) cy[0], button);
            }
        });
        GLFW.glfwSetKeyCallback(window, (win, key, scancode, action, mods) -> {
            // PRESS + REPEAT: held arrows nudge smoothly, backspace repeats.
            if ((action == GLFW.GLFW_PRESS || action == GLFW.GLFW_REPEAT)
                    && UIManager.get().hasActiveGUIs()) {
                UIManager.get().onKeyPress(key);
            }
        });
        GLFW.glfwSetCharCallback(window, (win, codepoint) -> {
            if (UIManager.get().hasActiveGUIs()) UIManager.get().onCharTyped(codepoint);
        });
        GLFW.glfwSetScrollCallback(window, (win, dx, dy) -> {
            if (UIManager.get().hasActiveGUIs()) {
                double[] cx = new double[1], cy = new double[1];
                GLFW.glfwGetCursorPos(win, cx, cy);
                UIManager.get().onScroll((int) cx[0], (int) cy[0], dy);
            }
        });
    }

    private static void freeCallback(Callback cb) {
        if (cb != null) cb.free();
    }
}
