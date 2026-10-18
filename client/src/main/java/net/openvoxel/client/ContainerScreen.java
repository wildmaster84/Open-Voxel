package net.openvoxel.client;

import net.openvoxel.engine.entity.PlayerEntity;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.widgets.ItemSlot;
import net.openvoxel.engine.ui.widgets.Label;
import net.openvoxel.engine.ui.widgets.Panel;
import net.openvoxel.engine.ui.widgets.Screen;

/**
 * Phase 6 default container window, generated at runtime when the server
 * opens a container and no builder-made screen export takes over. Plain
 * Theme styling: container slots on top ("container:N"), the player's
 * storage below ("player:N"); contents, clicks and refresh all come from
 * {@link InventoryBinder} via the slotIds.
 *
 * ESC closes (base Screen key handling) and tells the server via
 * CONTAINER_CLOSE; a server-initiated close just pops the screen
 * (see InventoryBinder). Extend this class (like UntitledInventoryScreen /
 * InventoryMenuScreen) to re-skin it.
 */
public class ContainerScreen extends Screen {

    private static final int COLS = 9;
    private static final float SLOT = 36, PAD = 4;

    private final int windowId;
    private final String title;
    private final int containerSlots;
    private final InventoryBinder binder;

    public ContainerScreen(Camera camera, int windowId, String title, int containerSlots) {
        super(camera); // in-game screen: pauses input while open
        this.windowId = windowId;
        this.title = title;
        this.containerSlots = Math.max(0, containerSlots);
        this.binder = InventoryBinder.attach(this);
    }

    @Override
    protected void build(float w, float h) {
        int playerSlots = PlayerEntity.DEFAULT_INVENTORY_SIZE;
        int contRows = Math.max(1, (containerSlots + COLS - 1) / COLS);
        int playRows = (playerSlots + COLS - 1) / COLS;
        float pad = 10, titleH = 22, gap = 14;
        float gridW = COLS * (SLOT + PAD) - PAD;
        float panelW = gridW + pad * 2;
        float panelH = pad + titleH
                + contRows * (SLOT + PAD) - PAD
                + gap
                + playRows * (SLOT + PAD) - PAD
                + pad;
        Panel panel = add(new Panel((w - panelW) / 2f, (h - panelH) / 2f, panelW, panelH,
                        Theme.PANEL[0], Theme.PANEL[1], Theme.PANEL[2], Theme.PANEL[3])
                .withBorder(2, Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]));
        panel.addChild(new Label(pad, pad + 2, title));

        float gy = pad + titleH;
        for (int i = 0; i < containerSlots; i++) {
            panel.addChild(new ItemSlot(
                    pad + (i % COLS) * (SLOT + PAD),
                    gy + (i / COLS) * (SLOT + PAD),
                    SLOT, SLOT, s -> {}))
                .setSlotId("container:" + i);
        }

        gy += contRows * (SLOT + PAD) - PAD + gap;
        for (int i = 0; i < playerSlots; i++) {
            panel.addChild(new ItemSlot(
                    pad + (i % COLS) * (SLOT + PAD),
                    gy + (i / COLS) * (SLOT + PAD),
                    SLOT, SLOT, s -> {}))
                .setSlotId("player:" + i);
        }
    }

    @Override
    public void onClose() {
        super.onClose();
        binder.detach();
        InventoryBinder.containerScreenClosed(this);
        // user-initiated close only: tell the server if OUR window is still
        // the open one (server close / window replacement must not send)
        InventoryBinder.closeWindowIfOpen(windowId);
    }

    /** The inventory hotkey closes the container screen too (same rule as
     *  the player inventory screen); ESC is the base Screen handling. */
    @Override
    public void onKeyPress(int key) {
        if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_I) {
            close();
            return;
        }
        super.onKeyPress(key);
    }
}
