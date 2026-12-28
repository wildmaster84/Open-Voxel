package net.openvoxel.builder;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.widgets.Widget;

/**
 * Palette card: widget types grouped in sections, scrollable, hover rows
 * with a "+" affordance. Clicking a row asks the designer to add one.
 */
public class PaletteWidget extends Widget {

    public interface AddHandler { void add(String type); }

    private static final class Item {
        final String type, label;
        Item(String type, String label) { this.type = type; this.label = label; }
    }

    private static final class Section {
        final String name;
        final Item[] items;
        Section(String name, Item[] items) { this.name = name; this.items = items; }
    }

    private static final Section[] SECTIONS = {
            new Section("BASIC", new Item[]{
                    new Item("button", "Button"), new Item("label", "Label"),
                    new Item("image", "Image"), new Item("textfield", "Text Field"),
                    new Item("checkbox", "Checkbox"), new Item("slider", "Slider")}),
            new Section("CONTAINERS", new Item[]{
                    new Item("panel", "Panel"), new Item("window", "Window"),
                    new Item("vbox", "VBox"), new Item("hbox", "HBox"),
                    new Item("scrollbox", "Scroll Box"), new Item("spacer", "Spacer")}),
            new Section("GAME", new Item[]{
                    new Item("itemslot", "Item Slot"), new Item("invgrid", "Inventory Grid"),
                    new Item("pingbars", "Ping Bars"), new Item("playerpreview", "Player Preview")}),
    };

    private static final float SECTION_H = 22f;
    private static final float ITEM_H = 24f;
    private static final float PAD_TOP = 4f;

    private final AddHandler onAdd;
    private float scroll;
    private float mouseX, mouseY;

    public PaletteWidget(float x, float y, float w, float h, AddHandler onAdd) {
        super(x, y, w, h);
        this.onAdd = onAdd;
    }

    private float contentTop() { return y + BuilderUi.HEADER_H + 1; }
    private float viewH() { return height - BuilderUi.HEADER_H - 1; }

    private float contentHeight() {
        float h = PAD_TOP * 2;
        for (Section s : SECTIONS) h += SECTION_H + s.items.length * ITEM_H;
        return h;
    }

    private float maxScroll() {
        return Math.max(0f, contentHeight() - viewH());
    }

    @Override
    public void update(float mx, float my) {
        super.update(mx, my);
        mouseX = mx;
        mouseY = my;
    }

    /** Row under the cursor: returns the item type, or null (section header / none). */
    private String itemAt(float my) {
        if (my < contentTop() || my > y + height) return null;
        float ry = contentTop() + PAD_TOP - scroll;
        for (Section s : SECTIONS) {
            ry += SECTION_H;
            for (Item it : s.items) {
                if (my >= ry && my < ry + ITEM_H) return it.type;
                ry += ITEM_H;
            }
        }
        return null;
    }

    @Override
    public boolean onClick(float mx, float my, int button) {
        if (button != 0) return false;
        String type = itemAt(my);
        if (type != null) {
            onAdd.add(type);
            return true;
        }
        return true; // clicks inside the palette card are its own
    }

    @Override
    public boolean onScroll(float mx, float my, double dy) {
        if (!hovered) return false;
        scroll = Math.max(0f, Math.min(maxScroll(), scroll - (float) dy * 26f));
        return true;
    }

    @Override
    protected void renderWidget() {
        BuilderUi.card(x, y, width, height);
        BuilderUi.cardHeader(x, y, width, "PALETTE");
        scroll = Math.max(0f, Math.min(maxScroll(), scroll));

        float ct = contentTop();
        float vh = viewH();
        BuilderUi.Clip clip = BuilderUi.clip(x + 1, ct, width - 2, vh);

        String hoverType = itemAt(mouseY);
        float ry = ct + PAD_TOP - scroll;
        for (Section s : SECTIONS) {
            BuilderUi.text(s.name, x + 12, ry, SECTION_H, 0.8f,
                    new float[]{BuilderUi.DIM[0], BuilderUi.DIM[1], BuilderUi.DIM[2], 0.75f});
            ry += SECTION_H;
            for (Item it : s.items) {
                boolean hover = it.type.equals(hoverType);
                if (hover) {
                    GLUIRenderer.drawPanel(x + 4, ry, width - 8, ITEM_H,
                            BuilderUi.HOVER[0], BuilderUi.HOVER[1], BuilderUi.HOVER[2], BuilderUi.HOVER[3]);
                    GLUIRenderer.drawPanel(x + 4, ry, 2, ITEM_H,
                            BuilderUi.ACCENT[0], BuilderUi.ACCENT[1], BuilderUi.ACCENT[2], 0.9f);
                }
                BuilderUi.text(it.label, x + 16, ry, ITEM_H, 1f,
                        hover ? BuilderUi.TEXT : BuilderUi.TEXT);
                if (hover) {
                    BuilderUi.textRight("+", x + width - 12, ry, ITEM_H, 1f, BuilderUi.ACCENT);
                }
                ry += ITEM_H;
            }
        }
        BuilderUi.unclip(clip);

        BuilderUi.scrollbar(x + width - 7, ct, vh, contentHeight(), scroll, vh);
    }
}
