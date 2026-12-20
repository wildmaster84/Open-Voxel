package net.openvoxel.engine.entity;

import net.openvoxel.engine.character.PlayerModel;

/**
 * Debug NPC: a player-model entity. The hitbox is the model's full bounds
 * (arms included), rotated about Y by the entity's yaw, so the box turns with
 * the drawn model. Physics (gravity, collision) is the Entity default.
 */
public class DebugEntity extends Entity {

    public DebugEntity() {
        super(EntityType.DEBUG, 0);
        hitboxFromModelBounds(PlayerModel.createDefault());
        solid = true; // other entities collide with its hitbox
    }

    @Override
    public void tick() {
    }
}
