package net.openvoxel.engine.events.player;

import net.openvoxel.engine.events.GameEvent;

public class ClickEvent extends GameEvent {
    public enum ClickType { LEFT, MIDDLE, RIGHT }
    public final ClickType type;
    public final int worldX, worldY, worldZ;
    public final boolean onBlock;
    public final boolean entity;
    public final int entityId;

    public ClickEvent(ClickType type, int worldX, int worldY, int worldZ) {
        this(type, worldX, worldY, worldZ, true, false, 0);
    }

    public ClickEvent(ClickType type, int worldX, int worldY, int worldZ, boolean onBlock) {
        this(type, worldX, worldY, worldZ, onBlock, false, 0);
    }

    public ClickEvent(ClickType type, int worldX, int worldY, int worldZ, boolean onBlock,
                      boolean entity, int entityId) {
        this.type = type;
        this.worldX = worldX;
        this.worldY = worldY;
        this.worldZ = worldZ;
        this.onBlock = onBlock;
        this.entity = entity;
        this.entityId = entityId;
    }
}
