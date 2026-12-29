package net.openvoxel.client;

import net.openvoxel.client.net.NetClient;
import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.crafting.Recipe;
import net.openvoxel.engine.entity.PlayerEntity;
import net.openvoxel.engine.item.Inventory;
import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.item.Material;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.widgets.ItemSlot;
import net.openvoxel.engine.ui.widgets.ScaleBox;
import net.openvoxel.engine.ui.widgets.Screen;
import net.openvoxel.engine.ui.widgets.ScrollBox;
import net.openvoxel.engine.ui.widgets.Widget;
import org.lwjgl.glfw.GLFW;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

public class CraftingBenchScreen extends Screen {

    private static final float DW = 854f, DH = 480f;

    private static final float ASCENT = 14f;

    private static final float HEADER_X = 24f;
    private static final float TITLE_Y = 14f, TITLE_SCALE = 1.35f;

    private static final float CONTENT_SCALE = 0.62f;
    private static final float CONTENT_W = DW * CONTENT_SCALE, CONTENT_H = DH * CONTENT_SCALE;
    private static final float CONTENT_X = (DW - CONTENT_W) / 2f, CONTENT_Y = (DH - CONTENT_H) / 2f;

    private static final float BG_PAD = 18f;
    private static final float BG_X = CONTENT_X - BG_PAD, BG_Y = CONTENT_Y - BG_PAD;
    private static final float BG_W = CONTENT_W + BG_PAD * 2f, BG_H = CONTENT_H + BG_PAD * 2f;

    private static final float PREVIEW_CX = 78f, PREVIEW_CY = 150f, PREVIEW_SIZE = 64f;
    private static final float PREVIEW_TEXT_X = 146f;

    private static final float CRAFT_X = 24f, CRAFT_Y = 250f, CRAFT_W = 210f, CRAFT_H = 38f;

    private static final float INV_SLOT = 26f, INV_STEP = 30f, INV_Y = 318f, INV_X = 24f;
    private static final float HOTBAR_Y = 444f;

    private static final float COL_R_X = 434f, COL_R_W = 396f;
    private static final float LIST_Y = 88f, LIST_H = 380f;
    private static final float ROW_H = 46f, ROW_GAP = 5f;

    private static final String STATION = "workbench";

    private enum State { IDLE, PENDING, CRAFTING, DONE }

    private final InventoryBinder binder;
    private ScrollBox recipeScroll;

    private List<Recipe> recipes = Collections.emptyList();
    private int selIdx = 0;

    private State state = State.IDLE;
    private String activeId = null;
    private float craftT = 0f, craftDur = 0f;
    private float doneT = 0f;
    private String failMsg = null;
    private float failT = 0f;
    private boolean craftHover = false;

    public CraftingBenchScreen(Camera camera) {
        super(camera);
        binder = InventoryBinder.attach(this);
        recipes = ClientRecipes.forStation(STATION);
        ClientRecipes.setCraftListener(this::onCraftResult);
    }

    @Override
    protected void build(float w, float h) {
        ScaleBox root = add(new ScaleBox(0, 0, w, h, DW, DH));
        root.addChild(new Background());
        ScaleBox content = root.addChild(new ScaleBox(CONTENT_X, CONTENT_Y, CONTENT_W, CONTENT_H, DW, DH));
        content.addChild(new Header());
        content.addChild(new PreviewPanel());
        content.addChild(new CraftButton());

        recipeScroll = content.addChild(new ScrollBox(COL_R_X, LIST_Y, COL_R_W, LIST_H)
                .spacing(ROW_GAP)
                .barWidth(6f)
                .barColor(Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], 0.5f)
                .thumbColor(Theme.BLUE[0], Theme.BLUE[1], Theme.BLUE[2], 0.9f));
        for (int i = 0; i < recipes.size(); i++) {
            recipeScroll.addChild(new RecipeRow(i));
        }

        for (int i = 0; i < 40; i++) {
            int col = i % 10, row = i / 10;
            ItemSlot s = content.addChild(new ItemSlot(
                    INV_X + col * INV_STEP, INV_Y + row * INV_STEP, INV_SLOT, INV_SLOT, null));
            s.setSlotId("player:" + i);
        }
        for (int i = 0; i < 10; i++) {
            ItemSlot s = content.addChild(new ItemSlot(
                    INV_X + i * INV_STEP, HOTBAR_Y, INV_SLOT, INV_SLOT, null));
            s.setSlotId("player:" + (40 + i));
        }
    }

    private static PlayerEntity localPlayer() {
        VoxelEngine eng = VoxelEngine.getEngine();
        return eng != null ? eng.getLocalPlayer() : null;
    }

    private static int countOf(PlayerEntity me, String material) {
        if (me == null) return 0;
        Inventory inv = me.inventory();
        int n = 0;
        for (int i = 0; i < inv.size(); i++) {
            ItemStack s = inv.get(i);
            if (s != null && s.material().itemName().equals(material)) n += s.count();
        }
        return n;
    }

    private static boolean canCraft(PlayerEntity me, Recipe r) {
        for (Recipe.Ingredient in : r.inputs) {
            if (countOf(me, in.item) < in.count) return false;
        }
        return true;
    }

    private static String missingText(PlayerEntity me, Recipe r) {
        for (Recipe.Ingredient in : r.inputs) {
            int have = countOf(me, in.item);
            if (have < in.count) {
                return Recipe.pretty(in.item).toLowerCase(Locale.ROOT) + " " + have + "/" + in.count;
            }
        }
        return "";
    }

    private static String secs(float s) {
        return String.format(Locale.ROOT, "%.1f s", s);
    }

    private void select(int idx) {
        if (state == State.PENDING || state == State.CRAFTING) return;
        int n = recipes.size();
        if (n == 0) return;
        selIdx = ((idx % n) + n) % n;
        if (state == State.DONE) state = State.IDLE;
    }

    private void fail(String msg) {
        failMsg = msg;
        failT = 2500f;
    }

    private void startCraft() {
        if (state == State.PENDING || state == State.CRAFTING) return;
        if (recipes.isEmpty()) return;
        Recipe r = recipes.get(selIdx);
        if (!canCraft(localPlayer(), r)) {
            fail("missing " + missingText(localPlayer(), r));
            return;
        }
        NetClient net = ClientMain.getNet();
        if (net == null) {
            fail("not connected");
            return;
        }
        state = State.PENDING;
        activeId = r.id;
        failMsg = null;
        failT = 0f;
        net.sendCraftRequest(r.id);
    }

    private void onCraftResult(String recipeId, boolean ok, String message) {
        if (activeId == null || !activeId.equals(recipeId)) return;
        if (ok) {
            Recipe r = ClientRecipes.byId(recipeId);
            state = State.CRAFTING;
            craftT = 0f;
            craftDur = r != null ? Math.max(1f, r.seconds * 1000f) : 1000f;
        } else {
            state = State.IDLE;
            activeId = null;
            fail(message == null || message.isEmpty() ? "failed" : message);
        }
    }

    @Override
    public void onTick(long tickDelta) {
        super.onTick(tickDelta);
        if (failT > 0f) {
            failT -= tickDelta;
            if (failT <= 0f) failMsg = null;
        }
        if (state == State.CRAFTING) {
            craftT += tickDelta;
            if (craftT >= craftDur) {
                state = State.DONE;
                craftT = 0f;
                craftDur = 0f;
                doneT = 1500f;
            }
        } else if (state == State.DONE) {
            doneT -= tickDelta;
            if (doneT <= 0f) {
                state = State.IDLE;
                activeId = null;
            }
        }
    }

    @Override
    public void onClose() {
        super.onClose();
        ClientRecipes.setCraftListener(null);
        binder.detach();
    }

    @Override
    public void onKeyPress(int key) {
        if (key == GLFW.GLFW_KEY_C) {
            close();
            return;
        }
        super.onKeyPress(key);
    }

    private static ItemStack stack(String material, int count) {
        Material m = Material.byName(material);
        if (m == null) return null;
        return new ItemStack(m, count);
    }

    private static void text(String s, float x, float topY, float scale, float[] c) {
        GLUIRenderer.drawText(s, x, topY + ASCENT * scale, scale, c[0], c[1], c[2], c[3]);
    }

    private static void textRight(String s, float rightX, float topY, float scale, float[] c) {
        float w = GLUIRenderer.getTextWidth(s) * scale;
        text(s, rightX - w, topY, scale, c);
    }

    private static void drawCount(int count, float x, float y, float scale) {
        if (count <= 1) return;
        String s = String.valueOf(count);
        GLUIRenderer.drawText(s, x + 1f, y + 1f, scale, 0f, 0f, 0f, 0.85f);
        GLUIRenderer.drawText(s, x, y, scale, 1f, 1f, 1f, 1f);
    }

    private static void drawDiamond(float cx, float cy, float r, float[] col, float a) {
        GLUIRenderer.drawQuad(cx, cy - r, cx + r, cy, cx, cy + r, cx - r, cy,
                col[0], col[1], col[2], a);
    }

    private static void drawGlow(float cx, float cy, float size) {
        for (int i = 5; i >= 0; i--) {
            float r = size * (0.58f + i * 0.14f);
            float a = 0.11f - i * 0.013f;
            drawDiamond(cx, cy, r, Theme.BLUE, a);
        }
        drawDiamond(cx, cy, size * 0.52f, Theme.BLUE, 0.14f);
    }

    private final class Background extends Widget {
        Background() { super(0, 0, DW, DH); }

        @Override
        protected void renderWidget() {
            GLUIRenderer.drawGradientV(BG_X, BG_Y, BG_W, BG_H,
                    0.082f, 0.108f, 0.184f, 1f,
                    0.031f, 0.039f, 0.063f, 1f);
            for (int i = 4; i >= 0; i--) {
                float r = 150f + i * 40f;
                drawDiamond(DW / 2f, DH / 2f, r, Theme.BLUE, 0.012f);
            }
            GLUIRenderer.drawGradientH(BG_X, BG_Y, 90f, BG_H, 0f, 0f, 0f, 0.28f, 0f, 0f, 0f, 0f);
            GLUIRenderer.drawGradientH(BG_X + BG_W - 90f, BG_Y, 90f, BG_H, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0.28f);
            GLUIRenderer.drawGradientV(BG_X, BG_Y, BG_W, 50f, 0f, 0f, 0f, 0.22f, 0f, 0f, 0f, 0f);
            GLUIRenderer.drawGradientV(BG_X, BG_Y + BG_H - 50f, BG_W, 50f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0.22f);
            GLUIRenderer.drawBorder(BG_X, BG_Y, BG_W, BG_H, 1.5f,
                    Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], 0.9f);
        }
    }

    private final class Header extends Widget {
        Header() { super(0, 0, DW, DH); }

        @Override
        protected void renderWidget() {

            text("WORKBENCH", HEADER_X, TITLE_Y, TITLE_SCALE, Theme.TEXT);
            float tw = GLUIRenderer.getTextWidth("WORKBENCH") * TITLE_SCALE;
            text("station crafting", HEADER_X + tw + 18f, 26f, 0.85f, Theme.TEXT_DIM);
            textRight("C / ESC to close", COL_R_X + COL_R_W, 22f, 0.75f, Theme.TEXT_DIM);

            text("WHAT YOU CAN MAKE", COL_R_X, 66f, 0.75f, Theme.TEXT_DIM);
            text("INVENTORY", INV_X, 296f, 0.75f, Theme.TEXT_DIM);
            if (recipes.isEmpty()) {
                text("no recipes loaded from the server", COL_R_X, LIST_Y + 8f, 0.85f, Theme.TEXT_DIM);
            }
        }
    }

    private final class PreviewPanel extends Widget {
        PreviewPanel() { super(HEADER_X, 70f, 400f, 170f); }

        @Override
        protected void renderWidget() {
            if (recipes.isEmpty()) return;
            Recipe r = recipes.get(selIdx);
            PlayerEntity me = localPlayer();
            boolean ready = canCraft(me, r);
            drawGlow(PREVIEW_CX, PREVIEW_CY, PREVIEW_SIZE);
            ItemSlot.drawStackIcon(stack(r.outputItem, r.outputCount),
                    PREVIEW_CX, PREVIEW_CY, PREVIEW_SIZE);
            drawCount(r.outputCount, PREVIEW_CX + PREVIEW_SIZE * 0.24f,
                    PREVIEW_CY + PREVIEW_SIZE * 0.24f, 0.85f);

            text(r.name, PREVIEW_TEXT_X, 118f, 1.3f, Theme.TEXT);
            text(r.needsText(), PREVIEW_TEXT_X, 148f, 0.8f, Theme.TEXT_DIM);
            if (state == State.CRAFTING && craftDur > 0f) {
                text(String.format(Locale.ROOT, "crafting - %.1f / %.1f s",
                        craftT / 1000f, craftDur / 1000f), PREVIEW_TEXT_X, 168f, 0.8f, Theme.TEXT_DIM);
            } else if (state == State.PENDING) {
                text("requesting...", PREVIEW_TEXT_X, 168f, 0.8f, Theme.TEXT_DIM);
            } else if (state == State.DONE) {
                text("done", PREVIEW_TEXT_X, 168f, 0.8f, Theme.GREEN);
            } else if (failMsg != null) {
                text(failMsg, PREVIEW_TEXT_X, 168f, 0.8f, Theme.RED);
            } else if (ready) {
                text("ready - " + secs(r.seconds), PREVIEW_TEXT_X, 168f, 0.8f, Theme.GREEN);
            } else {
                text("missing " + missingText(me, r), PREVIEW_TEXT_X, 168f, 0.8f, Theme.RED);
            }
        }
    }

    private final class CraftButton extends Widget {
        CraftButton() { super(CRAFT_X, CRAFT_Y, CRAFT_W, CRAFT_H); }

        @Override
        public void update(float mouseX, float mouseY) {
            super.update(mouseX, mouseY);
            craftHover = hovered;
        }

        @Override
        protected void renderWidget() {
            boolean ready = !recipes.isEmpty() && canCraft(localPlayer(), recipes.get(selIdx))
                    && state == State.IDLE;
            GLUIRenderer.drawGradientV(CRAFT_X, CRAFT_Y, CRAFT_W, CRAFT_H,
                    ready ? 0.102f : 0.070f, ready ? 0.137f : 0.086f,
                    ready ? 0.220f : 0.141f, 1f,
                    ready ? 0.067f : 0.051f, ready ? 0.086f : 0.067f,
                    ready ? 0.141f : 0.098f, 1f);
            if (state == State.CRAFTING && craftDur > 0f) {
                float fw = CRAFT_W * Math.max(0f, Math.min(1f, craftT / craftDur));
                GLUIRenderer.drawGradientV(CRAFT_X, CRAFT_Y, fw, CRAFT_H,
                        Theme.GREEN_DEEP[0], Theme.GREEN_DEEP[1], Theme.GREEN_DEEP[2], 0.9f,
                        Theme.GREEN_DEEP[0] * 0.7f, Theme.GREEN_DEEP[1] * 0.7f,
                        Theme.GREEN_DEEP[2] * 0.7f, 0.9f);
            }
            float[] bc = (craftHover && ready) ? Theme.BLUE : Theme.BORDER;
            GLUIRenderer.drawBorder(CRAFT_X, CRAFT_Y, CRAFT_W, CRAFT_H, 1.5f,
                    bc[0], bc[1], bc[2], bc[3]);

            String cl = state == State.CRAFTING ? "CRAFTING" : "CRAFT";
            float cs = 1.15f;
            float ctw = GLUIRenderer.getTextWidth(cl) * cs;
            float cth = GLUIRenderer.getFontHeight() * cs;
            float[] tc = ready ? Theme.TEXT : Theme.TEXT_DIM;
            GLUIRenderer.drawText(cl, CRAFT_X + (CRAFT_W - ctw) / 2f,
                    CRAFT_Y + (CRAFT_H - cth) / 2f + cth * 0.75f, cs, tc[0], tc[1], tc[2], tc[3]);
        }

        @Override
        public boolean onClick(float mouseX, float mouseY, int button) {
            if (button != 0) return false;
            startCraft();
            return true;
        }
    }

    /** One row of the recipe scrollbox. */
    private final class RecipeRow extends Widget {
        final int idx;

        RecipeRow(int idx) {
            super(0, 0, 10, ROW_H);
            this.idx = idx;
        }

        @Override
        protected void renderWidget() {
            Recipe r = recipes.get(idx);
            boolean sel = (idx == selIdx);
            boolean ready = canCraft(localPlayer(), r);
            boolean active = r.id.equals(activeId)
                    && (state == State.PENDING || state == State.CRAFTING);
            if (sel) {
                GLUIRenderer.drawGradientH(x, y, width, height,
                        Theme.BLUE[0], Theme.BLUE[1], Theme.BLUE[2], 0.22f,
                        Theme.BLUE[0], Theme.BLUE[1], Theme.BLUE[2], 0.03f);
                GLUIRenderer.drawRect(x, y, 2.5f, height, Theme.BLUE[0], Theme.BLUE[1], Theme.BLUE[2], 1f);
            } else if (hovered) {
                GLUIRenderer.drawRect(x, y, width, height, 1f, 1f, 1f, 0.04f);
            }
            ItemSlot.drawStackIcon(stack(r.outputItem, r.outputCount), x + 26f, y + height / 2f, 34f);
            drawCount(r.outputCount, x + 35f, y + height / 2f + 3f, 0.7f);
            text(r.name, x + 52f, y + 4f, 1.05f, ready || sel ? Theme.TEXT : Theme.TEXT_DIM);
            text(r.needsText(), x + 52f, y + 25f, 0.8f, Theme.TEXT_DIM);
            if (active) {
                textRight("crafting", x + width - 10f, y + 12f, 0.95f, Theme.GREEN);
            } else if (ready) {
                textRight(secs(r.seconds), x + width - 10f, y + 12f, 0.95f, Theme.GREEN);
            } else {
                textRight("missing", x + width - 10f, y + 12f, 0.95f, Theme.RED);
            }
        }

        @Override
        public boolean onClick(float mouseX, float mouseY, int button) {
            if (button != 0) return false;
            if (recipeScroll != null && !recipeScroll.contains(mouseX, mouseY)) return false;
            select(idx);
            return true;
        }
    }
}
