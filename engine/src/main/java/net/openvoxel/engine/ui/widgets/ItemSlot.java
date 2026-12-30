package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.item.Material;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.ui.BlockIconRenderer;
import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.world.block.BlockRegistry;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import net.openvoxel.engine.world.block.Block;

/**
 * Inventory slot: dark well, border, isometric block icon, stack count in
 * the bottom-right (MC convention), hover highlight, click callback.
 * Empty slot (no item) renders the sunken well only -- grids of these are
 * chest/container/inventory menus.
 */
public class ItemSlot extends Widget {

    // Palette-mapped (was hardcoded grays): sunken well, raised fill, border.
    private static final float[] EMPTY_BG = Theme.SUNKEN;
    private static final float[] FILLED_BG = Theme.HOVER;
    private static final float[] SLOT_BORDER = Theme.BORDER;
    /** FILLED_BG brightened for hover, precomputed -- the hover path used
     *  to allocate a fresh float[] every frame. */
    private static final float[] HOVER_BG = {
            FILLED_BG[0] + 0.06f, FILLED_BG[1] + 0.06f, FILLED_BG[2] + 0.06f, 1f};

    private Block item;
    private int count;
    /** The real contents when driven by the item system; takes precedence
     *  over the legacy item/count pair when set. */
    private ItemStack stack;
    private final Consumer<ItemSlot> onClick;
    /** Logical address binding this slot to a live inventory source
     *  ("player:12", "container:3", "main_hand", "off_hand"); null = unbound
     *  (design-time/manual slot). The engine only carries the string --
     *  parsing and wiring live in the client's InventoryBinder. */
    private String slotId;
    /** Full click callback (every mouse button); takes precedence over the
     *  legacy left-click-only consumer when set. */
    private SlotClickHandler clickHandler;

    /** Item-texture path -> shared Texture (same cache discipline as Image:
     *  widgets are rebuilt on resize, Textures must not be). */
    private static final Map<String, Texture> ITEM_TEX_CACHE = new HashMap<>();

    public ItemSlot(float x, float y, float width, float height, Consumer<ItemSlot> onClick) {
        super(x, y, width, height);
        this.onClick = onClick;
    }

    /** Binds a real item stack (clears the legacy block pair). Null = empty. */
    public ItemSlot stack(ItemStack stack) {
        this.stack = stack;
        this.item = null;
        this.count = 0;
        return this;
    }

    /** Binds a logical slot address (null/empty = unbound). Pure metadata:
     *  the runtime binder resolves it against the live inventory. */
    public ItemSlot setSlotId(String slotId) {
        this.slotId = slotId == null || slotId.trim().isEmpty() ? null : slotId.trim();
        return this;
    }

    /** The bound slot address, or null when this slot is manual. */
    public String slotId() { return slotId; }

    /** Installs a click handler that sees every mouse button (0 = left,
     *  1 = right). Replaces the legacy left-click consumer path. */
    public ItemSlot clickHandler(SlotClickHandler handler) {
        this.clickHandler = handler;
        return this;
    }

    /** Click callback carrying the mouse button (left/right/shift-aware
     *  consumers; the modifier state is read at click time by the caller). */
    public interface SlotClickHandler {
        void onClick(ItemSlot slot, int button);
    }

    /** Sets the slot contents (legacy block-item path); count <= 1 hides
     *  the count label. Clears any bound stack. */
    public ItemSlot item(Block type, int count) {
        this.item = type;
        this.count = Math.max(0, count);
        this.stack = null;
        return this;
    }

    public ItemSlot clear() {
        this.item = null;
        this.count = 0;
        this.stack = null;
        return this;
    }

    public Block getItem() { return item; }
    public int getCount() { return count; }
    public ItemStack getStack() { return stack; }

    /**
     * Draws a stack's icon centered at (cx, cy): block items use the real
     * isometric block model (BlockIconRenderer), other items their texture
     * (color-tinted when the stack carries one). Reused by anything that
     * renders stacks outside a slot (cursor stack, hotbar).
     * @return false when there was nothing drawable (caller may label it)
     */
    public static boolean drawStackIcon(ItemStack stack, float cx, float cy, float size) {
        if (stack == null) return false;
        Material mat = stack.material();
        if (mat.block() != null) {
            boolean drawn = BlockIconRenderer.drawBlockIcon(mat.block(), cx, cy, size);
            if (!drawn) {
                Texture tex = mat.block().getTextureForFace(2);
                if (tex == null) tex = mat.block().getTextureForFace(0);
                if (tex != null) {
                    GLUIRenderer.drawTexture(tex, cx - size / 2f, cy - size / 2f, size, size);
                    drawn = true;
                }
            }
            return drawn;
        }
        if (mat.texturePath() != null) {
            Texture tex = ITEM_TEX_CACHE.computeIfAbsent(mat.texturePath(), Texture::new);
            int color = stack.color(-1);
            float x = cx - size / 2f, y = cy - size / 2f;
            if (color >= 0) {
                GLUIRenderer.drawTexture(tex, x, y, size, size,
                        ((color >> 16) & 0xFF) / 255f,
                        ((color >> 8) & 0xFF) / 255f,
                        (color & 0xFF) / 255f, 1f);
            } else {
                GLUIRenderer.drawTexture(tex, x, y, size, size);
            }
            return true;
        }
        return false;
    }

    @Override
    protected void renderWidget() {
        boolean filled = stack != null || item != null;
        float[] bg = filled ? FILLED_BG : EMPTY_BG;
        if (selected) bg = Theme.SELECTED;
        else if (hovered && filled) bg = HOVER_BG;
        GLUIRenderer.drawRect(x, y, width, height, bg[0], bg[1], bg[2], bg[3]);

        float[] bc = hovered ? Theme.BLUE : SLOT_BORDER;
        GLUIRenderer.drawBorder(x, y, width, height, 1f, bc[0], bc[1], bc[2], bc[3]);

        if (stack != null) {
            float iconSize = Math.min(width, height) - 12;
            drawStackIcon(stack, x + width / 2f, y + height / 2f, iconSize);
            if (stack.count() > 1) {
                String s = String.valueOf(stack.count());
                float scale = 0.7f;
                float tw = GLUIRenderer.getTextWidth(s) * scale;
                float th = GLUIRenderer.getFontHeight() * scale;
                float tx = x + width - tw - 4;
                float ty = y + height - th - 2;
                GLUIRenderer.drawText(s, tx + 1, ty + 1, scale, 0f, 0f, 0f, 0.9f);
                GLUIRenderer.drawText(s, tx, ty, scale, 1f, 1f, 1f, 1f);
            }
        } else if (item != null) {
            float iconSize = Math.min(width, height) - 12;
            float icx = x + width / 2f;
            float icy = y + height / 2f;
            boolean drawn = BlockIconRenderer.drawBlockIcon(item, icx, icy, iconSize);
            if (!drawn) {
                Texture tex = item.getTextureForFace(2);
                if (tex == null) tex = item.getTextureForFace(0);
                if (tex != null) {
                    GLUIRenderer.drawTexture(tex, icx - iconSize / 2f, icy - iconSize / 2f,
                            iconSize, iconSize);
                }
            }
            if (count > 1) {
                String s = String.valueOf(count);
                float scale = 0.7f;
                float tw = GLUIRenderer.getTextWidth(s) * scale;
                float th = GLUIRenderer.getFontHeight() * scale;
                float tx = x + width - tw - 4;
                float ty = y + height - th - 2;
                GLUIRenderer.drawText(s, tx + 1, ty + 1, scale, 0f, 0f, 0f, 0.9f);
                GLUIRenderer.drawText(s, tx, ty, scale, 1f, 1f, 1f, 1f);
            }
        }
    }

    @Override
    public boolean onClick(float mouseX, float mouseY, int button) {
        if (clickHandler != null) { clickHandler.onClick(this, button); return true; }
        if (button == 0 && onClick != null) { onClick.accept(this); return true; }
        return false;
    }
}
