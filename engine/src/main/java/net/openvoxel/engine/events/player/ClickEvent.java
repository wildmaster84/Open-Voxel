package net.openvoxel.engine.events.player;

import net.openvoxel.engine.events.GameEvent;

public class ClickEvent extends GameEvent {
    public enum ClickType { LEFT, MIDDLE, RIGHT }
    public final ClickType type;
    public final int worldX, worldY, worldZ;
    /**
     * False when the click hit no block (sky, or a face past the reach).
     * The coords are then meaningless and only item-use behaviors apply -
     * a fishing rod casts at the sky, a throwable is thrown into open air.
     * Block placement and block interaction must ignore these events.
     */
    public final boolean onBlock;

    public ClickEvent(ClickType type, int worldX, int worldY, int worldZ) {
        this(type, worldX, worldY, worldZ, true);
    }

    public ClickEvent(ClickType type, int worldX, int worldY, int worldZ, boolean onBlock) {
        this.type = type;
        this.worldX = worldX;
        this.worldY = worldY;
        this.worldZ = worldZ;
        this.onBlock = onBlock;
    }
}
