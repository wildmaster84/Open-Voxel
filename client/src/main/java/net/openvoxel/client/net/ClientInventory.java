package net.openvoxel.client.net;

import java.util.Arrays;

import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.entity.PlayerEntity;
import net.openvoxel.engine.item.Inventory;
import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.net.Protocol;

/**
 * Client mirror of the server-authoritative inventory (protocol v10).
 * NetClient parses INVENTORY_SYNC / CONTAINER_* frames on the reader thread
 * and hands them here through ClientMain.runOnMainThread — the same handoff
 * ServerUiScreen uses — so everything in this class is render-thread state
 * and the inventory UI never observes a half-applied sync.
 *
 * Slot model: window 0 is the player inventory (slots 0..N-1, N =
 * player.inventory().size()). A container window W &gt; 0 is slots 0..M-1 =
 * container contents (a local mirror — the client tracks no block entities)
 * followed by M..M+N-1 = player storage. Hands and the held stack use the
 * reserved ids (SLOT_MAIN_HAND / SLOT_OFF_HAND / SLOT_CURSOR). The server
 * is authoritative: nothing here predicts, every change arrives as a sync.
 */
public final class ClientInventory {

    /** Fired when the synced main hand changes (render thread). ClientMain
     *  points this at the camera's block-in-hand visual. */
    public static volatile java.util.function.Consumer<ItemStack> mainHandVisualHook;

    /** UI hook (the phase 6 inventory screen subscribes here). All
     *  callbacks fire on the render thread. */
    public interface Listener {
        /** A sync was applied to window 0 or the open container. */
        default void onInventoryChanged() {}
        /** A container window opened; the slot mirror is allocated. */
        default void onContainerOpened(int windowId, String title, int size) {}
        /** The container window closed (server close or session leave). */
        default void onContainerClosed(int windowId) {}
    }

    private int openWindowId; // 0 = no container window open
    private String openWindowTitle = "";
    private int openContainerSize; // M in the slot model above
    private ItemStack[] containerSlots = new ItemStack[0];
    /** Local mirror of the stack on the cursor; the server is authoritative. */
    private ItemStack cursorStack;
    private volatile Listener listener;

    /** Any thread: subscribe for inventory/container events. Delivery is
     *  always on the render thread (the queue the events arrive through). */
    public void setListener(Listener listener) { this.listener = listener; }

    public int openWindowId() { return openWindowId; }
    public String openWindowTitle() { return openWindowTitle; }
    public int openContainerSize() { return openContainerSize; }
    public ItemStack cursorStack() { return cursorStack; }

    /** Container contents slot (0..M-1); null when empty or out of range. */
    public ItemStack containerSlot(int slot) {
        return slot >= 0 && slot < containerSlots.length ? containerSlots[slot] : null;
    }

    /** Render-thread: apply a parsed INVENTORY_SYNC. slots/stacks are
     *  parallel arrays, already sanity-capped by the net reader. */
    void applySync(int windowId, boolean full, int[] slots, ItemStack[] stacks,
                   int hotbarSelection) {
        PlayerEntity me = localPlayer();
        if (me == null) return; // between worlds: nowhere to apply
        // Selection FIRST: the main-hand pseudo-entry below writes into
        // MAIN_HAND_SLOT + selection, so it must be current before any
        // entry lands. A changed selection also moves the held item.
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
                // A full window sync covers the player half of the window
                // too — clear everything this window's slot model owns.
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
            // Sync for a window we don't have open (raced the close) — drop.
            return;
        }
        Listener l = listener;
        if (l != null) l.onInventoryChanged();
    }

    /** Render-thread: CONTAINER_OPEN — store the window, allocate the
     *  container mirror. A server that opens without closing first simply
     *  replaces the previous window (it is authoritative). */
    void openContainer(int windowId, String title, int size) {
        openWindowId = windowId;
        openWindowTitle = title;
        openContainerSize = size;
        containerSlots = new ItemStack[size];
        Listener l = listener;
        if (l != null) l.onContainerOpened(windowId, title, size);
    }

    /** Render-thread: CONTAINER_CLOSE — only the open window can close. */
    void closeContainer(int windowId) {
        if (openWindowId == 0 || windowId != openWindowId) return;
        clearWindow();
        Listener l = listener;
        if (l != null) l.onContainerClosed(windowId);
    }

    /** Render-thread: the session ended — window state and the cursor
     *  mirror must not leak into the next join. */
    void reset() {
        int wasOpen = openWindowId;
        clearWindow();
        cursorStack = null;
        if (wasOpen != 0) {
            Listener l = listener;
            if (l != null) l.onContainerClosed(wasOpen);
        }
    }

    /** One entry aimed at the player half of a window: reserved ids go to
     *  hands/cursor, anything else is a storage slot shifted by base. */
    private void applyPlayerSlot(PlayerEntity me, int base, int slot, ItemStack stack) {
        if (slot == Protocol.SLOT_MAIN_HAND) {
            me.setMainHand(stack);
            // First-person visual follows the authoritative hand (v11):
            // the palette renders its pick optimistically, the sync confirms.
            java.util.function.Consumer<ItemStack> hook = mainHandVisualHook;
            if (hook != null) hook.accept(stack);
            return;
        }
        if (slot == Protocol.SLOT_OFF_HAND) { me.setOffHand(stack); return; }
        if (slot == Protocol.SLOT_CURSOR) { cursorStack = stack; return; }
        int idx = slot - base;
        Inventory inv = me.inventory();
        // Out-of-range slots from a buggy/malicious server are ignored.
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
