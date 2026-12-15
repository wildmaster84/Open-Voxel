package net.openvoxel.engine.entity;

import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.world.World;

/**
 * A player as an entity — local or remote. Movement/physics state lives
 * here; input handling stays in InputHandler (local) or the net layer
 * (remote). Appearance/username are client-side concerns on top.
 */
public class PlayerEntity extends Entity {
    /** Storage slots shown by the current player-inventory UI
     *  (untitledInventory has 50: a 10x4 grid plus a 10-slot hotbar row).
     *  The UI shapes the size, not vice versa. */
    public static final int DEFAULT_INVENTORY_SIZE = 50;

    public String username = "";
    /** Auth uuid — empty for offline/local players. */
    public String uuid = "";

    /** Server-authoritative game mode (Protocol.MODE_SURVIVAL /
     *  MODE_CREATIVE). The server owns it and pushes it via the GAME_MODE
     *  packet; the client only reads it (to gate the creative palette).
     *  Creative by default: the game has no survival acquisition loop yet,
     *  so a server that wants survival must say so (--gamemode survival). */
    public int gameMode = net.openvoxel.engine.net.Protocol.MODE_CREATIVE;

    // ---- hands ----
    // Equipment is main hand + off hand only: no armor slots, the custom
    // model system owns appearance. The main hand is not a separate stack:
    // it IS the first hotbar slot (MC-style — the hotbar row is the
    // equipment row), so selecting a block shows it in the UI and anything
    // placed in that slot is what the player builds with. Off hand stays
    // its own stack; the server owns both like everything else.
    /** Storage slot the main hand aliases: the first hotbar cell. */
    public static final int MAIN_HAND_SLOT = DEFAULT_INVENTORY_SIZE - 10;

    /** Selected hotbar slot (0-9). The main hand POINTS at
     *  MAIN_HAND_SLOT + this -- nothing moves between slots. Server-
     *  authoritative (rides every INVENTORY_SYNC); the client predicts
     *  on wheel input and is healed by the sync. */
    private int hotbarSelection;
    public int hotbarSelection() { return hotbarSelection; }
    public void setHotbarSelection(int sel) {
        this.hotbarSelection = Math.max(0, Math.min(9, sel));
    }

    private ItemStack offHand;

    public PlayerEntity() {
        super(EntityType.PLAYER, DEFAULT_INVENTORY_SIZE);
        // Players already swim (PhysicsEngine's buoyancy + swim-up), so the
        // generic float would pin them to the surface and they could never
        // dive. Mobs and drops get the float; players opt out.
        this.floatOnWater = false;
    }

    /** The main hand is the SELECTED hotbar slot (pointer, not a fixed
     *  slot): MAIN_HAND_SLOT + hotbarSelection. */
    public ItemStack mainHand() {
        int slot = MAIN_HAND_SLOT + hotbarSelection;
        return slot < inventory().size() ? inventory().get(slot) : null;
    }
    public ItemStack offHand()               { return offHand; }
    public void setMainHand(ItemStack stack) {
        int slot = MAIN_HAND_SLOT + hotbarSelection;
        if (slot < inventory().size()) inventory().set(slot, stack);
    }
    public void setOffHand(ItemStack stack)  { offHand = stack; }

    /** Riders sit on the shoulders (piggyback). */
    @Override public double rideOffsetY() { return 1.6; }

    @Override
    public void tick() {
        // Player movement is driven by input/net, not by autonomous logic.
    }

    /** Player physics (gravity, swim, landing) belongs to PhysicsEngine and
     *  the net layer, so the shared entity step is a no-op here. */
    @Override
    public void integrate(World world, double dt) { }
}
