package net.openvoxel.client;

import net.openvoxel.client.net.AppearanceLoader;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.ui.widgets.PlayerPreview;
import org.lwjgl.glfw.GLFW;

/** In-game inventory menu: the builder-designed screen (untitledInventory),
 *  opened and closed with I (ESC also closes, via Screen). Input pausing and
 *  cursor release are handled by the base Screen/UIManager. PlayerPreview
 *  widgets show the local player's real skin/model once AppearanceLoader
 *  has fetched it (async -- may land after the screen is already open). */
public class InventoryMenuScreen extends UntitledInventoryScreen {

    private long appliedAppearance = -1;
    /** Phase 6: drives every ItemSlot that carries a slotId (live content +
     *  click routing); slots without one stay manual. */
    private final InventoryBinder binder;

    public InventoryMenuScreen(Camera camera) {
        super(camera);
        binder = InventoryBinder.attach(this);
    }

    @Override
    public void onClose() {
        super.onClose();
        binder.detach();
    }

    @Override
    protected void build(float w, float h) {
        super.build(w, h);
        appliedAppearance = -1; // widgets were rebuilt -- re-apply to the fresh instances
    }

    @Override
    public void onTick(long tickDelta) {
        super.onTick(tickDelta);
        long v = AppearanceLoader.getLocalVersion();
        if (v == appliedAppearance) return;
        if (AppearanceLoader.getLocalModel() == null && AppearanceLoader.getLocalSkin() == null) return;
        java.util.List<PlayerPreview> previews = widgetsOf(PlayerPreview.class);
        if (previews.isEmpty()) return; // not built yet -- retry next tick
        for (PlayerPreview pp : previews) {
            pp.useAppearance(AppearanceLoader.getLocalModel(), AppearanceLoader.getLocalSkin());
        }
        appliedAppearance = v;
        System.out.println("[inventory] preview appearance applied (model="
                + (AppearanceLoader.getLocalModel() != null) + ", skin="
                + (AppearanceLoader.getLocalSkin() != null) + ")");
    }

    @Override
    public void onKeyPress(int key) {
        if (key == GLFW.GLFW_KEY_I) {
            close();
            return;
        }
        super.onKeyPress(key);
    }
}
