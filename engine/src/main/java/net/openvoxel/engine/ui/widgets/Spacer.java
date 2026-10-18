package net.openvoxel.engine.ui.widgets;

/**
 * Invisible space consumer for box containers: give it a fill weight to
 * push siblings apart, or leave weight 0 with a fixed size for a gap.
 * Renders nothing at runtime.
 */
public class Spacer extends Widget {

    public Spacer(float x, float y, float width, float height) {
        super(x, y, width, height);
    }

    @Override
    protected void renderWidget() {}
}
