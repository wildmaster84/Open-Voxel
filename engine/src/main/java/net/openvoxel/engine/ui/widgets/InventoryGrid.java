package net.openvoxel.engine.ui.widgets;

public class InventoryGrid extends Container {

    private int count;
    private boolean vertical;
    private float slotSize = 30f;
    private float spacing = 4f;
    private String slotBase = "player";
    private int slotStart;

    public InventoryGrid(float x, float y, float width, float height, int count) {
        super(x, y, width, height);
        this.count = Math.max(1, count);
        rebuildSlots();
    }

    public InventoryGrid direction(String dir) {
        vertical = dir != null && dir.trim().equalsIgnoreCase("vertical");
        rebuildSlots();
        return this;
    }

    public InventoryGrid slotSize(float s) {
        slotSize = Math.max(4f, s);
        rebuildSlots();
        return this;
    }

    public InventoryGrid spacing(float s) {
        spacing = Math.max(0f, s);
        return this;
    }

    public InventoryGrid slotBase(String base, int start) {
        slotBase = base == null ? "" : base.trim();
        slotStart = start;
        rebuildSlots();
        return this;
    }

    public int getCount() { return count; }
    public boolean isVertical() { return vertical; }
    public float getSlotSize() { return slotSize; }
    public float getSpacing() { return spacing; }

    private void rebuildSlots() {
        children.clear();
        slots.clear();
        for (int i = 0; i < count; i++) {
            ItemSlot slot = new ItemSlot(0, 0, slotSize, slotSize, s -> {});
            if (!slotBase.isEmpty()) slot.setSlotId(slotBase + ":" + (slotStart + i));
            addChild(slot);
        }
    }

    @Override
    protected void arrange() {
        float cx = x, cy = y;
        for (Widget child : children) {
            child.setBounds(cx, cy, slotSize, slotSize);
            if (vertical) cy += slotSize + spacing;
            else cx += slotSize + spacing;
        }
    }
}
