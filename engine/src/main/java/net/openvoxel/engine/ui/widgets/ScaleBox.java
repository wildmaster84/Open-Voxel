package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.ui.GLUIRenderer;


/**
 * UMG-style ScaleBox: children are laid out in a fixed DESIGN coordinate
 * space (designW x designH) and the whole subtree is rendered uniformly
 * scaled to fit this widget's rect, letterboxed and centered. The UI looks
 * identical at any window size -- positions, sizes, borders and text all
 * scale together via a GL transform. Mouse input is inverse-mapped so
 * hit-testing and hover work in design space.
 */
public class ScaleBox extends Container {

    private final float designW, designH;
    private float scale = 1f, offsetX, offsetY;

    public ScaleBox(float x, float y, float width, float height, float designW, float designH) {
        super(x, y, width, height);
        this.designW = designW;
        this.designH = designH;
    }

    public float getScale() { return scale; }
    public float getOffsetX() { return offsetX; }
    public float getOffsetY() { return offsetY; }

    private void computeTransform() {
        scale = Math.min(width / designW, height / designH);
        offsetX = x + (width - designW * scale) / 2f;
        offsetY = y + (height - designH * scale) / 2f;
    }

    @Override
    protected void renderWidget() {
        computeTransform();
        GLUIRenderer.pushMatrix();
        GLUIRenderer.translate(offsetX, offsetY);
        GLUIRenderer.scale(scale, scale);
        for (Widget child : children) {
            if (child.isVisible()) child.render();
        }
        GLUIRenderer.popMatrix();
    }

    @Override
    public void update(float mouseX, float mouseY) {
        computeTransform();
        hovered = visible && enabled && contains(mouseX, mouseY);
        float dx = (mouseX - offsetX) / scale;
        float dy = (mouseY - offsetY) / scale;
        for (Widget child : children) child.update(dx, dy);
    }

    @Override
    public void onClick(float mouseX, float mouseY, int button) {
        computeTransform();
        super.onClick((mouseX - offsetX) / scale, (mouseY - offsetY) / scale, button);
    }

    @Override
    public boolean onScroll(float mouseX, float mouseY, double dy) {
        computeTransform();
        return super.onScroll((mouseX - offsetX) / scale, (mouseY - offsetY) / scale, dy);
    }
}
