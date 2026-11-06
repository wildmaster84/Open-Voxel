package net.openvoxel.client;

import net.openvoxel.client.net.ClientInventory;
import net.openvoxel.client.net.NetClient;
import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.entity.PlayerEntity;
import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.UIManager;
import net.openvoxel.engine.ui.widgets.ItemSlot;
import net.openvoxel.engine.ui.widgets.Screen;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * Phase 6: binds the {@code slotId} design-time metadata on {@link ItemSlot}s
 * to the live inventories (local player + the open container window).
 *
 * Address grammar (a plain string set in the builder / exported code):
 *   "player:N"     storage slot N of the local player (wire slot N while no
 *                  window is open; containerSize+N inside a container window)
 *   "container:N"  slot N of the open container window (wire slot N; unbound
 *                  -- inert -- while no window is open)
 *   "main_hand" / "off_hand"  the player's hand stacks (reserved wire ids)
 * Slots with no slotId stay fully manual (the binder never touches them).
 *
 * A bound screen only needs two things: attach() in the constructor and
 * detach() from onClose(); everything else (content refresh, click routing,
 * cursor-stack rendering, container open/close) is driven from here:
 *  - ClientMain.install(this binder) on join, uninstall() on disconnect;
 *  - frame() from the engine frame hook every frame: re-pulls stacks into
 *    bound slots (cheap; also re-discovers widgets after a screen rebuild)
 *    and draws the cursor stack under the mouse.
 * No client-side prediction: clicks only send SLOT_CLICK; the server's
 * INVENTORY_SYNC echo is what changes the visuals (ClientInventory).
 */
public final class InventoryBinder {

    // ------------------------------------------------------------------
    // Pure mapping (unit-testable, no GL / engine state)
    // ------------------------------------------------------------------

    /** slotId -> wire slot index for the CURRENT window state, or -1 when
     *  the address cannot be served right now (bad grammar, no window open,
     *  container index past the mirrored window). Hand ids pass through as
     *  the reserved wire constants. */
    public static int wireSlot(String slotId, int openWindowId, int containerSize) {
        if (slotId == null) return -1;
        String s = slotId.trim();
        if (s.equals("main_hand")) return Protocol.SLOT_MAIN_HAND;
        if (s.equals("off_hand")) return Protocol.SLOT_OFF_HAND;
        if (s.startsWith("player:")) {
            int n = parseIndex(s.substring(7));
            if (n < 0) return -1;
            return openWindowId == 0 ? n : containerSize + n;
        }
        if (s.startsWith("container:")) {
            int n = parseIndex(s.substring(10));
            if (n < 0) return -1;
            if (openWindowId == 0) return -1;      // no window: nothing to click
            return n < containerSize ? n : -1;      // past the mirror: invalid
        }
        return -1;
    }

    /** Small strict non-negative int parse (no exceptions as control flow,
     *  capped length so it cannot overflow). */
    private static int parseIndex(String s) {
        if (s.isEmpty() || s.length() > 5) return -1;
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return -1;
            n = n * 10 + (c - '0');
        }
        return n;
    }

    // ------------------------------------------------------------------
    // Static registry / net wiring
    // ------------------------------------------------------------------

    private static final List<InventoryBinder> ACTIVE = new ArrayList<>();
    private static NetClient boundNet;
    private static ContainerScreen containerScreen;

    /** Installs the single ClientInventory listener. Call on every join:
     *  the NetClient (and its ClientInventory) is recreated per session. */
    public static void install(NetClient net) {
        boundNet = net;
        if (net == null) return;
        net.getClientInventory().setListener(new ClientInventory.Listener() {
            @Override public void onInventoryChanged() {
                refreshAll();
            }
            @Override public void onContainerOpened(int windowId, String title, int size) {
                openContainerScreen(windowId, title, size);
            }
            @Override public void onContainerClosed(int windowId) {
                popContainerScreen();
            }
        });
    }

    /** Called on disconnect so clicks/cursor reads no longer see a dead session. */
    public static void uninstall() {
        boundNet = null;
    }

    private static ClientInventory inv() {
        return boundNet != null ? boundNet.getClientInventory() : null;
    }

    // ------------------------------------------------------------------
    // Per-screen binding
    // ------------------------------------------------------------------

    private final Screen screen;

    private InventoryBinder(Screen screen) {
        this.screen = screen;
    }

    /** Attach to a screen; from then on its slotId'd ItemSlots are live.
     *  The screen MUST call detach() from onClose(). */
    public static InventoryBinder attach(Screen screen) {
        InventoryBinder b = new InventoryBinder(screen);
        screen.outsideClickHook = InventoryBinder::onOutsideClick;
        ACTIVE.add(b);
        return b;
    }

    public void detach() {
        screen.outsideClickHook = null;
        ACTIVE.remove(this);
    }

    /** Clicked the world beyond the window with a stack on the cursor:
     *  throw it (MC convention — left = whole stack, right = one item).
     *  The server confirms with the cursor riding the click delta. */
    private static void onOutsideClick(int button) {
        ClientInventory inv = inv();
        NetClient n = boundNet;
        if (inv == null || n == null || !n.isRunning()) return;
        if (inv.cursorStack() == null) return; // nothing to throw
        int action = button == 0 ? Protocol.CLICK_DROP
                 : button == 1 ? Protocol.CLICK_DROP_ONE : -1;
        if (action < 0) return;
        n.sendSlotClick(inv.openWindowId(), Protocol.SLOT_OUTSIDE, action);
    }

    private static void refreshAll() {
        for (int i = 0; i < ACTIVE.size(); i++) ACTIVE.get(i).refresh();
    }

    /** Re-scan the screen (screens rebuild their widgets on resize) and pull
     *  the live stacks into every bound slot. Runs every frame while open. */
    private void refresh() {
        ClientInventory inv = inv();
        VoxelEngine eng = VoxelEngine.getEngine();
        PlayerEntity me = eng != null ? eng.getLocalPlayer() : null;
        for (ItemSlot slot : screen.widgetsOf(ItemSlot.class)) {
            String id = slot.slotId();
            if (id == null) continue; // manual slot: never touched
            slot.clickHandler(this::onSlotClick);
            slot.stack(stackFor(id, me, inv));
        }
    }

    private void onSlotClick(ItemSlot slot, int button) {
        ClientInventory inv = inv();
        if (inv == null) return;
        int wire = wireSlot(slot.slotId(), inv.openWindowId(), inv.openContainerSize());
        if (wire < 0) return;
        int action;
        if (isShiftDown()) {
            action = Protocol.CLICK_SHIFT;
        } else if (button == 0) {
            action = Protocol.CLICK_LEFT;
        } else if (button == 1) {
            action = Protocol.CLICK_RIGHT;
        } else {
            return;
        }
        NetClient n = boundNet;
        if (n != null && n.isRunning()) {
            n.sendSlotClick(inv.openWindowId(), wire, action);
        }
    }

    /** slotId -> live stack right now (null = render the slot empty). The
     *  player half reads the local player entity (always current); the
     *  container half reads the server mirror. */
    private static ItemStack stackFor(String slotId, PlayerEntity me, ClientInventory inv) {
        String s = slotId.trim();
        if (s.equals("main_hand")) return me != null ? me.mainHand() : null;
        if (s.equals("off_hand")) return me != null ? me.offHand() : null;
        if (s.startsWith("player:")) {
            int n = parseIndex(s.substring(7));
            if (n < 0 || me == null || n >= me.inventory().size()) return null;
            return me.inventory().get(n);
        }
        if (s.startsWith("container:")) {
            int n = parseIndex(s.substring(10));
            if (n < 0 || inv == null) return null;
            return inv.containerSlot(n);
        }
        return null;
    }

    private static boolean isShiftDown() {
        long win = UIManager.get().getWindow();
        if (win == 0) return false;
        return GLFW.glfwGetKey(win, GLFW.GLFW_KEY_LEFT_SHIFT) == GLFW.GLFW_PRESS
            || GLFW.glfwGetKey(win, GLFW.GLFW_KEY_RIGHT_SHIFT) == GLFW.GLFW_PRESS;
    }

    // ------------------------------------------------------------------
    // Frame hook: refresh + cursor stack
    // ------------------------------------------------------------------

    /** Called every frame from ClientMain's frame hook (render thread,
     *  after the UI pass): keeps bound slots current and draws the stack
     *  held on the cursor. */
    public static void frame() {
        if (!ACTIVE.isEmpty()) refreshAll();
        pollDropKey();
        renderTooltip();
        renderCursorStack();
    }

    // ------------------------------------------------------------------
    // Drop key (Q): hovered slot in a bound screen, or the main hand
    // in-world. Q drops one, Ctrl+Q the whole stack (MC convention).
    // ------------------------------------------------------------------

    private static boolean qWasDown;

    private static void pollDropKey() {
        long win = UIManager.get().getWindow();
        if (win == 0) return;
        boolean qDown = GLFW.glfwGetKey(win, GLFW.GLFW_KEY_Q) == GLFW.GLFW_PRESS;
        boolean edge = qDown && !qWasDown;
        qWasDown = qDown;
        if (!edge) return;
        ClientInventory inv = inv();
        NetClient n = boundNet;
        if (inv == null || n == null || !n.isRunning()) return; // menus / offline
        int action = isCtrlDown() ? Protocol.CLICK_DROP : Protocol.CLICK_DROP_ONE;
        if (!ACTIVE.isEmpty()) {
            for (InventoryBinder b : ACTIVE) {
                for (ItemSlot slot : b.screen.widgetsOf(ItemSlot.class)) {
                    String id = slot.slotId();
                    if (id == null || !slot.isHovered()) continue;
                    int wire = wireSlot(id, inv.openWindowId(), inv.openContainerSize());
                    if (wire < 0) return;
                    n.sendSlotClick(inv.openWindowId(), wire, action);
                    return;
                }
            }
        } else if (!UIManager.get().hasActiveGUIs()) {
            // In-world: toss from the main hand (server resolves the hand ref).
            n.sendSlotClick(0, Protocol.SLOT_MAIN_HAND, action);
        }
    }

    private static boolean isCtrlDown() {
        long win = UIManager.get().getWindow();
        if (win == 0) return false;
        return GLFW.glfwGetKey(win, GLFW.GLFW_KEY_LEFT_CONTROL) == GLFW.GLFW_PRESS
            || GLFW.glfwGetKey(win, GLFW.GLFW_KEY_RIGHT_CONTROL) == GLFW.GLFW_PRESS;
    }

    // ------------------------------------------------------------------
    // Hover tooltip: MC-style floating panel with the stack's display name
    // and lore lines, anchored to the cursor. Drawn before the cursor stack
    // so the dragged item stays on top; hidden while dragging (MC rule).
    // ------------------------------------------------------------------

    private static void renderTooltip() {
        if (ACTIVE.isEmpty()) return; // only while a bound screen is open
        ClientInventory inv = inv();
        if (inv == null || inv.cursorStack() != null) return;
        ItemSlot hovered = null;
        for (InventoryBinder b : ACTIVE) {
            for (ItemSlot slot : b.screen.widgetsOf(ItemSlot.class)) {
                if (slot.isHovered()) { hovered = slot; break; }
            }
            if (hovered != null) break;
        }
        if (hovered == null) return;

        String name = null;
        java.util.List<String> lore = java.util.List.of();
        String rawId = null;
        if (hovered.getStack() != null) {
            name = hovered.getStack().displayName();
            lore = hovered.getStack().lore();
            rawId = hovered.getStack().material().itemName();
        } else if (hovered.getItem() != null) { // legacy block-item path
            String raw = hovered.getItem().name().toLowerCase();
            StringBuilder sb = new StringBuilder(raw.length());
            for (String word : raw.split("_")) {
                if (word.isEmpty()) continue;
                if (sb.length() > 0) sb.append(' ');
                sb.append(Character.toUpperCase(word.charAt(0)));
                if (word.length() > 1) sb.append(word.substring(1));
            }
            name = sb.toString();
            rawId = "block:" + raw;
        }
        if (name == null) return; // empty slot

        long win = UIManager.get().getWindow();
        if (win == 0) return;
        int[] w = new int[1], h = new int[1];
        GLFW.glfwGetWindowSize(win, w, h);
        double[] mx = new double[1], my = new double[1];
        GLFW.glfwGetCursorPos(win, mx, my);

        float nameScale = 1.25f, loreScale = 1.0f, idScale = 0.9f;
        float fontH = GLUIRenderer.getFontHeight();
        float nameH = fontH * nameScale;
        float loreH = fontH * loreScale;
        float idH = fontH * idScale;
        float pad = 11;
        float tipW = GLUIRenderer.getTextWidth(name) * nameScale;
        for (String line : lore) {
            tipW = Math.max(tipW, GLUIRenderer.getTextWidth(line) * loreScale);
        }
        if (rawId != null) tipW = Math.max(tipW, GLUIRenderer.getTextWidth(rawId) * idScale);
        tipW += pad * 2;
        // drawText's y is the BASELINE: the box must cover ascent above it.
        float contentH = nameH;
        if (!lore.isEmpty()) contentH += 8 + lore.size() * (loreH + 5) - 5;
        if (rawId != null) contentH += 10 + idH; // registry id, MC advanced-tooltip style
        float tipH = pad * 2 + contentH + 6; // +6: absorbs font ascent drift so the last line stays inside

        // Anchor bottom-right of the cursor; flip/clamp at window edges.
        float tx = (float) mx[0] + 12;
        float ty = (float) my[0] + 8;
        if (tx + tipW > w[0]) tx = (float) mx[0] - tipW - 6;
        if (ty + tipH > h[0]) ty = h[0] - tipH - 4;
        if (tx < 0) tx = 4;
        if (ty < 0) ty = 4;

        GLUIRenderer.setup2DRendering(w[0], h[0]);
        // MC palette: near-black purple fill, violet border.
        GLUIRenderer.drawRect(tx, ty, tipW, tipH, 0.06f, 0.0f, 0.09f, 0.94f);
        GLUIRenderer.drawBorder(tx, ty, tipW, tipH, 1f, 0.31f, 0.10f, 0.63f, 0.9f);
        float ly = ty + pad + nameH; // first baseline = top pad + ascent
        GLUIRenderer.drawText(name, tx + pad + 1, ly + 1, nameScale, 0f, 0f, 0f, 0.9f);
        GLUIRenderer.drawText(name, tx + pad, ly, nameScale, 1f, 1f, 1f, 1f);
        ly += 8 + loreH;
        for (String line : lore) {
            GLUIRenderer.drawText(line, tx + pad, ly, loreScale, 0.66f, 0.66f, 0.66f, 1f);
            ly += loreH + 5;
        }
        if (rawId != null) {
            // Anchor from the box bottom, not the accumulated cursor: keeps the
            // line inside the panel even when font metrics drift a little.
            float idBaseline = ty + tipH - pad - 2;
            GLUIRenderer.drawText(rawId, tx + pad, idBaseline, idScale, 0.35f, 0.35f, 0.42f, 1f);
        }
        GLUIRenderer.restore3DRendering();
    }

    private static void renderCursorStack() {
        if (ACTIVE.isEmpty()) return; // only while a bound screen is open
        ClientInventory inv = inv();
        if (inv == null) return;
        ItemStack cursor = inv.cursorStack();
        if (cursor == null) return;
        long win = UIManager.get().getWindow();
        if (win == 0) return;
        int[] w = new int[1], h = new int[1];
        GLFW.glfwGetWindowSize(win, w, h);
        double[] mx = new double[1], my = new double[1];
        GLFW.glfwGetCursorPos(win, mx, my);
        float cx = (float) mx[0], cy = (float) my[0];
        GLUIRenderer.setup2DRendering(w[0], h[0]);
        float size = 32f;
        ItemSlot.drawStackIcon(cursor, cx, cy, size);
        if (cursor.count() > 1) {
            String s = String.valueOf(cursor.count());
            float scale = 0.7f;
            float tw = GLUIRenderer.getTextWidth(s) * scale;
            float th = GLUIRenderer.getFontHeight() * scale;
            float tx = cx + size / 2f - tw - 2;
            float ty = cy + size / 2f - th;
            GLUIRenderer.drawText(s, tx + 1, ty + 1, scale, 0f, 0f, 0f, 0.9f);
            GLUIRenderer.drawText(s, tx, ty, scale, 1f, 1f, 1f, 1f);
        }
        GLUIRenderer.restore3DRendering();
    }

    // ------------------------------------------------------------------
    // Container window screens (default runtime UI; a builder export can
    // replace createContainerScreen later)
    // ------------------------------------------------------------------

    private static void openContainerScreen(int windowId, String title, int size) {
        VoxelEngine eng = VoxelEngine.getEngine();
        if (eng == null || eng.getCamera() == null) return; // between worlds
        if (containerScreen != null) {
            // server replaced the window without closing; drop the old screen
            // (its onClose sees a different windowId and does not send close)
            ContainerScreen old = containerScreen;
            containerScreen = null;
            old.close();
        }
        containerScreen = new ContainerScreen(eng.getCamera(), windowId, title, size);
        UIManager.get().openGUI(containerScreen);
    }

    private static void popContainerScreen() {
        ContainerScreen cs = containerScreen;
        containerScreen = null;
        // pops the GUI; its onClose sees windowId already 0 -> no resend
        if (cs != null) cs.close();
    }

    /** Called from ContainerScreen.onClose for any close path (ESC, server
     *  close, disconnect sweep) so the static reference never leaks. */
    static void containerScreenClosed(ContainerScreen screen) {
        if (containerScreen == screen) containerScreen = null;
    }

    /** User-initiated close: tell the server to close the window, but only
     *  if that exact window is still the one mirrored as open (server-initiated
     *  closes and window replacement must not send anything). */
    static void closeWindowIfOpen(int windowId) {
        NetClient n = boundNet;
        if (n == null || !n.isRunning()) return;
        if (n.getClientInventory().openWindowId() == windowId) {
            n.sendContainerClose(windowId);
        }
    }
}
