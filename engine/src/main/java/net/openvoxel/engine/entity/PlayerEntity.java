package net.openvoxel.engine.entity;

import net.openvoxel.engine.item.ItemStack;

/**
 * A player as an entity — local or remote. Movement/physics state lives
 * here; input handling stays in InputHandler (local) or the net layer
 * (remote). Appearance/username are client-side concerns on top.
 */
public class PlayerEntity extends Entity {
    /** Storage slots shown by the current player-inventory UI
     *  (untitledInventory has 40). The UI shapes the size, not vice versa. */
    public static final int DEFAULT_INVENTORY_SIZE = 40;

    public String username = "";
    /** Auth uuid — empty for offline/local players. */
    public String uuid = "";

    // ---- hands ----
    // Equipment is main hand + off hand only: no armor slots, the custom
    // model system owns appearance. These are single stacks, separate from
    // the storage inventory; the server owns them like everything else.
    private ItemStack mainHand;
    private ItemStack offHand;

    public PlayerEntity() {
        super(EntityType.PLAYER, DEFAULT_INVENTORY_SIZE);
    }

    public ItemStack mainHand()              { return mainHand; }
    public ItemStack offHand()               { return offHand; }
    public void setMainHand(ItemStack stack) { mainHand = stack; }
    public void setOffHand(ItemStack stack)  { offHand = stack; }

    /** Riders sit on the shoulders (piggyback). */
    @Override public double rideOffsetY() { return 1.6; }

    @Override
    public void tick() {
        // Player movement is driven by input/net, not by autonomous logic.
    }
}
