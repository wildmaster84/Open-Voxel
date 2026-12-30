package net.openvoxel.engine.entity;

import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.character.PlayerModel;

public class PlayerEntity extends Entity {
    public static final int DEFAULT_INVENTORY_SIZE = 50;

    public String username = "";
    public String uuid = "";
    public int gameMode = net.openvoxel.engine.net.Protocol.MODE_CREATIVE;
    public static final int MAIN_HAND_SLOT = DEFAULT_INVENTORY_SIZE - 10;
    private int hotbarSelection;
    public int hotbarSelection() { return hotbarSelection; }
    public void setHotbarSelection(int sel) {
        this.hotbarSelection = Math.max(0, Math.min(9, sel));
    }

    private ItemStack offHand;

    public PlayerEntity() {
        super(EntityType.PLAYER, DEFAULT_INVENTORY_SIZE);
        this.floatOnWater = false;
        // The hitbox is the model's bounds; a custom model replaces it when applied.
        hitboxFromModel(PlayerModel.createDefault());
        setScale(net.openvoxel.engine.physics.PlayerDimensions.SCALE);
        this.stepHeight = 0.5;
    }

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

    @Override public double rideOffsetY() { return 1.6; }

    @Override
    public void tick() {
    }
}
