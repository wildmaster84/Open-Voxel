package net.openvoxel.client;

import net.openvoxel.engine.Settings;
import net.openvoxel.engine.audio.SoundEngine;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.ui.BlockIconRenderer;
import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.widgets.Button;
import net.openvoxel.engine.ui.widgets.Container;
import net.openvoxel.engine.ui.widgets.ItemSlot;
import net.openvoxel.engine.ui.widgets.Label;
import net.openvoxel.engine.ui.widgets.Panel;
import net.openvoxel.engine.ui.widgets.ScaleBox;
import net.openvoxel.engine.ui.widgets.Screen;
import net.openvoxel.engine.ui.widgets.ScrollBox;
import net.openvoxel.engine.ui.widgets.TextField;
import net.openvoxel.engine.ui.widgets.VBox;
import net.openvoxel.engine.ui.widgets.Widget;
import net.openvoxel.engine.world.AbstractBlock;
import net.openvoxel.engine.world.block.BlockRegistry;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import net.openvoxel.engine.world.block.Block;

/**
 * Creative-mode block palette (854x480 design space, ScaleBox-wrapped).
 *
 * Layout: a category column of icon tabs on the left, a search field in the
 * header, and a ScrollBox holding a fixed-column slot grid. Picking a slot
 * equips that block and notifies {@link #selectionHook} (ClientMain turns
 * that into CREATIVE_SET_HELD; the server owns the hand).
 *
 * Only blocks are listed: the grant packet carries a Block id, so custom
 * plugin items cannot be handed out through this path yet.
 */
public class CreativeInventoryScreen extends Screen {

    /** Called with the block the player picked. Wired in ClientMain. */
    public static volatile Consumer<Block> selectionHook;

    private static final float DESIGN_W = 854f, DESIGN_H = 480f;

    // panel frame (design space)
    private static final float PANEL_X = 117f, PANEL_Y = 40f, PANEL_W = 620f, PANEL_H = 400f;
    private static final float HEADER_H = 44f;
    private static final float BODY_Y = 48f, BODY_H = 314f;
    private static final float TAB_X = 14f, TAB_W = 104f, TAB_H = 30f, TAB_GAP = 4f;
    private static final float WELL_X = 126f, WELL_W = 480f;
    private static final int GRID_COLS = 8;
    private static final float SLOT_SIZE = 50f, SLOT_GAP = 6f;

    private static final float TITLE_SCALE = 1.25f;
    private static final float TAB_SCALE = 0.9f;
    private static final float FOOT_SCALE = 0.85f;

    private int activeTab = 0;
    private String query = "";

    private TextField searchField;
    private ScrollBox scroll;
    private SlotGrid grid;
    private Label countLabel;
    private final List<Tab> tabs = new ArrayList<>();

    public CreativeInventoryScreen(Camera camera) {
        super(camera);
    }

    // ---------------------------------------------------------------- build

    @Override
    protected void build(float w, float h) {
        tabs.clear();

        add(new Panel(0, 0, w, h, 0f, 0f, 0f, 0.45f));
        ScaleBox root = add(new ScaleBox(0, 0, w, h, DESIGN_W, DESIGN_H));

        Frame panel = root.addChild(new Frame(PANEL_X, PANEL_Y, PANEL_W, PANEL_H));

        Label title = panel.addChild(new Label(18f, centeredBaseline(HEADER_H / 2f, TITLE_SCALE),
                "Creative Inventory"));
        title.textScale(TITLE_SCALE);

        float clearW = 26f, fieldW = 240f;
        float clearX = PANEL_W - 18f - clearW;
        float fieldX = clearX - 6f - fieldW;
        searchField = panel.addChild(new TextField(fieldX, 9f, fieldW, 26f, "Search blocks"));
        searchField.setText(query);
        panel.addChild(new Button(clearX, 9f, clearW, 26f, "x", b -> {
            query = "";
            searchField.setText("");
            refresh();
        })).textScale(0.9f);

        // category column
        VBox tabColumn = panel.addChild(new VBox(TAB_X, BODY_Y, TAB_W, BODY_H));
        List<Category> cats = categories();
        for (int i = 0; i < cats.size(); i++) {
            Tab tab = new Tab(i, cats.get(i));
            tabColumn.addChild(tab);
            tabColumn.slot(tab).padding(0f, TAB_GAP / 2f);
            tabs.add(tab);
        }

        // content well: sunken panel + scroll box + slot grid
        Panel well = panel.addChild(new Panel(WELL_X, BODY_Y, WELL_W, BODY_H,
                Theme.SUNKEN[0], Theme.SUNKEN[1], Theme.SUNKEN[2], Theme.SUNKEN[3])
                .withBorder(1f, Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]));
        scroll = well.addChild(new ScrollBox(4f, 4f, WELL_W - 8f, BODY_H - 8f)
                .spacing(0f)
                .barWidth(6f)
                .thumbColor(Theme.GREEN[0], Theme.GREEN[1], Theme.GREEN[2], 0.9f));
        grid = new SlotGrid(GRID_COLS, SLOT_SIZE, SLOT_GAP);
        scroll.addChild(grid);

        Label hint = panel.addChild(new Label(18f, PANEL_H - 16f,
                "Left-click a block to equip it  |  ESC to close"));
        hint.textScale(FOOT_SCALE);
        hint.color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]);

        countLabel = panel.addChild(new Label(PANEL_W - 18f - 160f, PANEL_H - 16f, ""));
        countLabel.textScale(FOOT_SCALE);
        countLabel.align(Label.ALIGN_RIGHT);
        countLabel.setBounds(PANEL_W - 18f - 160f, PANEL_H - 16f, 160f, GLUIRenderer.getFontHeight());
        countLabel.color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]);

        // tooltip layer last so it draws above the clipped scroll content
        root.addChild(new TooltipLayer());

        refresh();
    }

    private static float centeredBaseline(float centerY, float scale) {
        return centerY + 0.25f * GLUIRenderer.getFontHeight() * scale;
    }

    // ------------------------------------------------------------- filtering

    private void refresh() {
        List<Category> cats = categories();
        if (activeTab < 0 || activeTab >= cats.size()) activeTab = 0;

        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        // A search looks through every block, not just the open tab; the All
        // tab is highlighted while it is active so the list has one owner.
        boolean searching = !q.isEmpty();
        Category cat = searching ? cats.get(0) : cats.get(activeTab);
        List<Block> list = new ArrayList<>();
        for (Block bt : cat.blocks) {
            if (q.isEmpty() || matches(bt, q)) list.add(bt);
        }

        Block held = heldType();
        List<ItemSlot> slots = new ArrayList<>(list.size());
        for (Block bt : list) {
            ItemSlot slot = new ItemSlot(0f, 0f, SLOT_SIZE, SLOT_SIZE, null);
            slot.item(bt, 1);
            slot.setSelected(bt == held);
            slot.clickHandler((s, button) -> {
                if (button == 0) pick(bt);
            });
            slots.add(slot);
        }
        if (grid != null) grid.setItems(slots);
        for (Tab t : tabs) t.setActive(searching ? t.index == 0 : t.index == activeTab);
        if (scroll != null) scroll.scrollTo(0f);
        if (countLabel != null) {
            countLabel.setText(list.size() + (list.size() == 1 ? " block" : " blocks"));
        }
    }

    private void pick(Block bt) {
        if (bt == null) return;
        if (camera != null) camera.setBlockInHand(new AbstractBlock(bt));
        Consumer<Block> hook = selectionHook;
        if (hook != null) hook.accept(bt);
        SoundEngine.playGlobal("ui.click");
        if (grid != null) {
            for (Widget w : grid.getChildren()) {
                if (w instanceof ItemSlot) {
                    ItemSlot s = (ItemSlot) w;
                    s.setSelected(s.getItem() == bt);
                }
            }
        }
    }

    private Block heldType() {
        if (camera == null) return null;
        AbstractBlock b = camera.getBlockInHand();
        return b == null ? null : b.getBlock();
    }

    private static boolean matches(Block bt, String q) {
        return displayName(bt).toLowerCase(Locale.ROOT).contains(q)
                || bt.getName().toLowerCase(Locale.ROOT).contains(q);
    }

    private static String displayName(Block bt) {
        StringBuilder sb = new StringBuilder();
        for (String part : bt.getName().toLowerCase(Locale.ROOT).split("_")) {
            if (part.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.toString();
    }

    // --------------------------------------------------------------- events

    @Override
    public void onTick(long tickDelta) {
        super.onTick(tickDelta);
        if (searchField != null) {
            String t = searchField.getText();
            if (!t.equals(query)) {
                query = t;
                refresh();
            }
        }
    }

    @Override
    public void onKeyPress(int key) {
        // E toggles the palette closed, like the open key -- but only when no
        // text field consumed the press (typing an "e" in the search box).
        boolean typing = false;
        for (TextField tf : widgetsOf(TextField.class)) {
            if (tf.keyPress(key)) typing = true;
        }
        if (typing) return;
        if (key == GLFW.GLFW_KEY_ESCAPE || key == Settings.get().bind("inventory")) {
            if (camera != null && camera.getInputHandler() != null) {
                camera.getInputHandler().swallowInventoryKeys();
            }
            close();
        }
    }

    // ------------------------------------------------------------ categories

    private static final class Category {
        final String name;
        final Block icon;
        final List<Block> blocks;

        Category(String name, Block icon, Block... blocks) {
            this.name = name;
            this.icon = icon;
            this.blocks = Arrays.asList(blocks);
        }
    }

    private static List<Category> cachedCategories;

    private static List<Category> categories() {
        if (cachedCategories != null) return cachedCategories;
        List<Block> all = new ArrayList<>();
        for (Block bt : BlockRegistry.all()) {
            if (bt == BlockRegistry.AIR || bt.hiddenFromInventory()) continue;
            all.add(bt);
        }
        List<Category> cats = new ArrayList<>();
        cats.add(new Category("All", BlockRegistry.GRASS, all.toArray(new Block[0])));
        cats.add(new Category("Terrain", BlockRegistry.DIRT,
                BlockRegistry.DIRT, BlockRegistry.GRASS, BlockRegistry.STONE, BlockRegistry.SAND,
                BlockRegistry.GRAVEL, BlockRegistry.SNOW, BlockRegistry.SNOWY_GRASS, BlockRegistry.BEDROCK));
        cats.add(new Category("Ores", BlockRegistry.DIAMOND_ORE,
                BlockRegistry.COAL_ORE, BlockRegistry.COPPER_ORE, BlockRegistry.IRON_ORE, BlockRegistry.GOLD_ORE,
                BlockRegistry.REDSTONE_ORE, BlockRegistry.LAPIS_ORE, BlockRegistry.DIAMOND_ORE,
                BlockRegistry.EMERALD_ORE));
        cats.add(new Category("Wood", BlockRegistry.OAK_LOG,
                BlockRegistry.OAK_LOG, BlockRegistry.OAK_LEAVES, BlockRegistry.DOOR));
        cats.add(new Category("Plants", BlockRegistry.FLOWER,
                BlockRegistry.FLOWER, BlockRegistry.TALLGRASS, BlockRegistry.PUMPKIN));
        cats.add(new Category("Building", BlockRegistry.SLAB,
                BlockRegistry.SLAB, BlockRegistry.STAIR, BlockRegistry.GLASS));
        cats.add(new Category("Decor", BlockRegistry.TORCH, BlockRegistry.TORCH, BlockRegistry.FIRE));
        cats.add(new Category("Liquids", BlockRegistry.WATER, BlockRegistry.WATER, BlockRegistry.LAVA));
        cachedCategories = cats;
        return cats;
    }

    // --------------------------------------------------------------- widgets

    /** Window frame: panel surface + a slightly lighter header band and a
     *  divider under it, then children as usual. */
    private static final class Frame extends Panel {
        Frame(float x, float y, float w, float h) {
            super(x, y, w, h, Theme.PANEL[0], Theme.PANEL[1], Theme.PANEL[2], 0.98f);
        }

        @Override
        protected void renderWidget() {
            GLUIRenderer.drawPanel(x, y, width, height,
                    Theme.PANEL[0], Theme.PANEL[1], Theme.PANEL[2], 0.98f);
            GLUIRenderer.drawGradientV(x + 1f, y + 1f, width - 2f, HEADER_H - 1f,
                    0.094f, 0.122f, 0.196f, 1f,
                    Theme.PANEL[0], Theme.PANEL[1], Theme.PANEL[2], 1f);
            GLUIRenderer.drawRect(x + 1f, y + HEADER_H, width - 2f, 1f,
                    Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], 0.8f);
            GLUIRenderer.drawBorder(x, y, width, height, 2f,
                    Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], 1f);
            arrange();
            for (Widget c : children) {
                if (c.isVisible()) c.render();
            }
        }
    }

    /** Left-column category tab: block icon + label, green accent when active. */
    private final class Tab extends Widget {
        final int index;
        final Category category;
        private boolean active;

        Tab(int index, Category category) {
            super(0f, 0f, TAB_W, TAB_H);
            this.index = index;
            this.category = category;
        }

        void setActive(boolean a) {
            active = a;
            selected = a;
        }

        @Override
        protected void renderWidget() {
            float[] bg = active ? Theme.SELECTED : (hovered ? Theme.HOVER : Theme.PANEL);
            GLUIRenderer.drawPanel(x, y, width, height, bg[0], bg[1], bg[2], 0.95f);
            float[] bc = active ? Theme.GREEN : Theme.BORDER;
            GLUIRenderer.drawBorder(x, y, width, height, 1f, bc[0], bc[1], bc[2], bc[3]);
            if (active) {
                GLUIRenderer.drawRect(x + 2f, y + 2f, 3f, height - 4f,
                        Theme.GREEN[0], Theme.GREEN[1], Theme.GREEN[2], 1f);
            }

            float iconSize = 22f;
            float icx = x + 10f + iconSize / 2f;
            float icy = y + height / 2f;
            if (!BlockIconRenderer.drawBlockIcon(category.icon, icx, icy, iconSize)) {
                Texture tex = category.icon.getTextureForFace(2);
                if (tex == null) tex = category.icon.getTextureForFace(0);
                if (tex != null) {
                    GLUIRenderer.drawTexture(tex, icx - iconSize / 2f, icy - iconSize / 2f,
                            iconSize, iconSize);
                }
            }

            float[] tc = active ? Theme.TEXT : Theme.TEXT_DIM;
            GLUIRenderer.drawText(category.name, x + 10f + iconSize + 6f,
                    centeredBaseline(y + height / 2f, TAB_SCALE), TAB_SCALE,
                    tc[0], tc[1], tc[2], tc[3]);
        }

        @Override
        public boolean onClick(float mouseX, float mouseY, int button) {
            if (button != 0) return false;
            if (activeTab != index) {
                activeTab = index;
                SoundEngine.playGlobal("ui.click");
                refresh();
            }
            return true;
        }
    }

    /** Fixed-column slot grid; its own height is the scrollable content
     *  height so the ScrollBox sizes and scrolls it correctly. */
    private static final class SlotGrid extends Container {
        private final int columns;
        private final float slotSize, gap;

        SlotGrid(int columns, float slotSize, float gap) {
            super(0f, 0f, 0f, 0f);
            this.columns = columns;
            this.slotSize = slotSize;
            this.gap = gap;
        }

        void setItems(List<ItemSlot> items) {
            children.clear();
            slots.clear();
            for (ItemSlot s : items) addChild(s);
            int rows = (items.size() + columns - 1) / columns;
            setBounds(x, y, width, rows == 0 ? 0f : rows * (slotSize + gap) - gap);
        }

        @Override
        protected void arrange() {
            for (int i = 0; i < children.size(); i++) {
                children.get(i).setBounds(
                        x + (i % columns) * (slotSize + gap),
                        y + (i / columns) * (slotSize + gap),
                        slotSize, slotSize);
            }
        }

        @Override
        protected void renderWidget() {
            if (children.isEmpty()) {
                String msg = "No blocks match";
                float scale = 0.9f;
                float tw = GLUIRenderer.getTextWidth(msg) * scale;
                GLUIRenderer.drawText(msg, x + Math.max(0f, (width - tw) / 2f), y + 34f, scale,
                        Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]);
                return;
            }
            super.renderWidget();
        }
    }

    /** Hover tooltip drawn above the scroll clip (the slots themselves sit
     *  inside the ScrollBox's scissor rect). */
    private final class TooltipLayer extends Widget {
        private float mx, my;

        TooltipLayer() {
            super(0f, 0f, DESIGN_W, DESIGN_H);
        }

        @Override
        public void update(float mouseX, float mouseY) {
            mx = mouseX;
            my = mouseY;
        }

        @Override
        protected void renderWidget() {
            if (scroll == null || grid == null || !scroll.contains(mx, my)) return;
            Block hoveredBlock = null;
            for (Widget w : grid.getChildren()) {
                if (w instanceof ItemSlot && w.isHovered()) {
                    hoveredBlock = ((ItemSlot) w).getItem();
                    break;
                }
            }
            if (hoveredBlock == null) return;

            String text = displayName(hoveredBlock);
            float scale = 0.9f;
            float tw = GLUIRenderer.getTextWidth(text) * scale;
            float th = GLUIRenderer.getFontHeight() * scale;
            float padX = 8f, padY = 5f;
            float bw = tw + padX * 2f, bh = th + padY * 2f;
            float bx = mx + 14f, by = my + 14f;
            if (bx + bw > DESIGN_W - 4f) bx = mx - 14f - bw;
            if (by + bh > DESIGN_H - 4f) by = my - 14f - bh;

            GLUIRenderer.drawPanel(bx, by, bw, bh, 0.031f, 0.043f, 0.078f, 0.96f);
            GLUIRenderer.drawBorder(bx, by, bw, bh, 1f,
                    Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], 1f);
            GLUIRenderer.drawText(text, bx + padX, by + padY + 0.75f * th, scale,
                    Theme.TEXT[0], Theme.TEXT[1], Theme.TEXT[2], 1f);
        }
    }
}
