package net.openvoxel.client.net;

import java.util.Arrays;

import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.entity.PlayerEntity;
import net.openvoxel.engine.item.Inventory;
import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.net.Protocol;

public final class ClientInventory {
    public static volatile java.util.function.Consumer<ItemStack> mainHandVisualHook;

    public interface Listener {
        default void onInventoryChanged() {}
        default void onContainerOpened(int windowId, String title, int size) {}
        default void onContainerClosed(int windowId) {}
    }

    private int openWindowId;
    private String openWindowTitle = "";
    private int openContainerSize;
    private ItemStack[] containerSlots = new ItemStack[0];
    private ItemStack cursorStack;
    private volatile Listener listener;

    public void setListener(Listener listener) { this.listener = listener; }

    public int openWindowId() { return openWindowId; }
    public String openWindowTitle() { return openWindowTitle; }
    public int openContainerSize() { return openContainerSize; }
    public ItemStack cursorStack() { return cursorStack; }

    public ItemStack containerSlot(int slot) {
        return slot >= 0 && slot < containerSlots.length ? containerSlots[slot] : null;
    }

    void applySync(int windowId, boolean full, int[] slots, ItemStack[] stacks,
                   int hotbarSelection) {
        PlayerEntity me = localPlayer();
        if (me == null) return;
        if (me.hotbarSelection() != hotbarSelection) {
            me.setHotbarSelection(hotbarSelection);
            java.util.function.Consumer<ItemStack> hook = mainHandVisualHook;
            if (hook != null) hook.accept(me.mainHand());
        }
        if (windowId == 0) {
            if (full) {
                me.inventory().clear();
                me.setMainHand(null);
                me.setOffHand(null);
                cursorStack = null;
            }
            for (int i = 0; i < slots.length; i++) applyPlayerSlot(me, 0, slots[i], stacks[i]);
        } else if (windowId == openWindowId) {
            int m = containerSlots.length;
            if (full) {
                Arrays.fill(containerSlots, null);
                me.inventory().clear();
                me.setMainHand(null);
                me.setOffHand(null);
                cursorStack = null;
            }
            for (int i = 0; i < slots.length; i++) {
                int slot = slots[i];
                if (slot >= 0 && slot < m) containerSlots[slot] = stacks[i];
                else applyPlayerSlot(me, m, slot, stacks[i]);
            }
        } else {
            return;
        }
        // A full sync can clear the main hand without an entry for it (the
        // server only sends non-null slots), so re-apply the hand visual from
        // the resolved stack rather than relying on the per-slot hook.
        java.util.function.Consumer<ItemStack> vis = mainHandVisualHook;
        if (vis != null) vis.accept(me.mainHand());
        Listener l = listener;
        if (l != null) l.onInventoryChanged();
    }

    void openContainer(int windowId, String title, int size) {
        openWindowId = windowId;
        openWindowTitle = title;
        openContainerSize = size;
        containerSlots = new ItemStack[size];
        Listener l = listener;
        if (l != null) l.onContainerOpened(windowId, title, size);
    }

    void closeContainer(int windowId) {
        if (openWindowId == 0 || windowId != openWindowId) return;
        clearWindow();
        Listener l = listener;
        if (l != null) l.onContainerClosed(windowId);
    }

    void reset() {
        int wasOpen = openWindowId;
        clearWindow();
        cursorStack = null;
        if (wasOpen != 0) {
            Listener l = listener;
            if (l != null) l.onContainerClosed(wasOpen);
        }
    }

    private void applyPlayerSlot(PlayerEntity me, int base, int slot, ItemStack stack) {
        if (slot == Protocol.SLOT_MAIN_HAND) {
            me.setMainHand(stack);
            java.util.function.Consumer<ItemStack> hook = mainHandVisualHook;
            if (hook != null) hook.accept(stack);
            return;
        }
        if (slot == Protocol.SLOT_OFF_HAND) { me.setOffHand(stack); return; }
        if (slot == Protocol.SLOT_CURSOR) { cursorStack = stack; return; }
        int idx = slot - base;
        Inventory inv = me.inventory();
        if (idx >= 0 && idx < inv.size()) inv.setSilently(idx, stack);
    }

    private void clearWindow() {
        openWindowId = 0;
        openWindowTitle = "";
        openContainerSize = 0;
        containerSlots = new ItemStack[0];
    }

    private static PlayerEntity localPlayer() {
        VoxelEngine eng = VoxelEngine.getEngine();
        return eng != null ? eng.getLocalPlayer() : null;
    }
}
