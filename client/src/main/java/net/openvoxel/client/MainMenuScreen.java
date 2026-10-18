package net.openvoxel.client;

import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.UIManager;
import net.openvoxel.engine.ui.widgets.Button;
import net.openvoxel.engine.ui.widgets.Label;
import net.openvoxel.engine.ui.widgets.MenuBackdrop;
import net.openvoxel.engine.ui.widgets.Screen;
import net.openvoxel.engine.ui.widgets.Widget;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;

/** Title screen: drifting voxel backdrop + gradient logo + menu buttons. */
public class MainMenuScreen extends Screen {
    public MainMenuScreen(int width, int height) {
        super(width, height);
    }

    @Override
    protected void build(float w, float h) {
        float cx = w / 2f;
        float bw = 300f, bh = 46f, gap = 12f;
        float y = h * 0.44f;

        // Backdrop FIRST so buttons keep click priority (reverse-order hit test).
        add(new MenuBackdrop(0, 0, w, h));

        add(new LogoTitle(w, h * 0.13f));

        add(new Button(cx - bw / 2, y, bw, bh, "Singleplayer", b -> {
            UIManager.get().closeAllGUIs();
            UIManager.get().openGUI(new SingleplayerScreen(windowWidth, windowHeight));
        }));
        add(new Button(cx - bw / 2, y + (bh + gap), bw, bh, "Multiplayer", b -> {
            UIManager.get().closeAllGUIs();
            UIManager.get().openGUI(new ServerSelectScreen(windowWidth, windowHeight));
        }));
        add(new Button(cx - bw / 2, y + 2 * (bh + gap), bw, bh, "Quit", b -> {
            VoxelEngine.getEngine().stop();
        }));

        // Footer: version left, site right.
        add(new Label(14, h - 24, "OpenVoxel " + VoxelEngine.getEngine().getVersion())
                .color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]));
        String site = "open-voxel.net";
        add(new Label(w - GLUIRenderer.getTextWidth(site) - 14, h - 24, site)
                .color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]));
    }

    @Override
    public void onKeyPress(int key) {
        // Root screen: Escape does nothing here (no closing the title screen).
        if (key == GLFW.GLFW_KEY_ESCAPE) return;
        super.onKeyPress(key);
    }

    /**
     * Menu logo: the voxel-dissolve logo texture (textures/logo.png).
     * Falls back to gradient text if the texture is missing.
     */
    private static class LogoTitle extends Widget {
        private Texture logo;
        private boolean tried;

        LogoTitle(float screenW, float y) {
            super(0, y, screenW, 90);
        }

        @Override
        protected void renderWidget() {
            if (!tried) {
                tried = true;
                try { logo = new Texture("textures/logo.png"); }
                catch (Exception e) { logo = null; }
            }
            if (logo == null || logo.getWidth() <= 0) {
                GradientTitle.render(this);
                return;
            }
            // Draw centered, ~46% of screen width, preserving aspect.
            float drawW = Math.min(520f, width * 0.46f);
            float drawH = drawW * logo.getHeight() / logo.getWidth();
            GLUIRenderer.drawTexture(logo, x + (width - drawW) / 2f, y, drawW, drawH);
        }
    }

    /** Text logo fallback: 3x scaled text with a green->blue->purple gradient. */
    private static class GradientTitle {
        // #7ef0a0 -> #4ec9f5 -> #b48cf2 (homepage logo gradient)
        private static final float[] C0 = {0.494f, 0.941f, 0.627f};
        private static final float[] C1 = {0.306f, 0.788f, 0.961f};
        private static final float[] C2 = {0.706f, 0.549f, 0.949f};

        static void render(Widget self) {
            renderInto(self.getX(), self.getY(), self.getWidth());
        }

        private static void renderInto(float x, float y, float width) {
            final String t = "OPEN VOXEL";
            final float tracking = 6f;
            final float scale = 3.2f;

            float total = 0;
            for (int i = 0; i < t.length(); i++)
                total += GLUIRenderer.getTextWidth(t.substring(i, i + 1)) + tracking;
            total -= tracking;

            float sx = x + (width - total * scale) / 2f;

            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPushMatrix();
            GL11.glTranslatef(sx, y, 0);
            GL11.glScalef(scale, scale, 1f);

            float pen = 0;
            int n = t.length() - 1;
            for (int i = 0; i < t.length(); i++) {
                String ch = t.substring(i, i + 1);
                float f = n == 0 ? 0f : (float) i / n;
                // two-segment lerp: C0 -> C1 (first half), C1 -> C2 (second half)
                float[] a = f < 0.55f ? C0 : C1;
                float[] b = f < 0.55f ? C1 : C2;
                float u = f < 0.55f ? f / 0.55f : (f - 0.55f) / 0.45f;
                float r = a[0] + (b[0] - a[0]) * u;
                float g = a[1] + (b[1] - a[1]) * u;
                float bl = a[2] + (b[2] - a[2]) * u;
                GLUIRenderer.drawText(ch, pen, 0, r, g, bl, 1f);
                pen += GLUIRenderer.getTextWidth(ch) + tracking;
            }

            GL11.glPopMatrix();
        }
    }
}
