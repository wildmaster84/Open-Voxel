package engine.entity;

/**
 * A player as an entity — local or remote. Movement/physics state lives
 * here; input handling stays in InputHandler (local) or the net layer
 * (remote). Appearance/username are client-side concerns on top.
 */
public class PlayerEntity extends Entity {
    public String username = "";
    /** Auth uuid — empty for offline/local players. */
    public String uuid = "";

    public PlayerEntity() {
        super(EntityType.PLAYER);
    }

    @Override
    public void tick() {
        // Player movement is driven by input/net, not by autonomous logic.
    }
}
