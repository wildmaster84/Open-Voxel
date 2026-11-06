package net.openvoxel.builder;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.widgets.Widget;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Widget hierarchy tree (UMG-style): indented rows, containers listed with
 * their children beneath. Click a row to select; scroll when the list
 * overflows; drag a row onto a container to reparent into it, onto a leaf
 * to insert after it, or into empty space to move it to the root.
 * Drags are polled each tick from DesignerScreen via pollDrag() (presses
 * arrive via Screen routing; there are no release events).
 */
public class TreeWidget extends Widget {

    private static final float ROW = 20f;
    private static final float INDENT = 14f;
    private static final float DRAG_THRESHOLD = 6f;

    /** Drop placement for a reparent. */
    public static final int DROP_INTO = 0; // into a container
    public static final int DROP_AFTER = 1; // sibling, right after the target row
    public static final int DROP_ROOT = 2;  // top level

    public interface ReparentHandler {
        /** @return true when the reparent was applied (false = rejected). */
        boolean reparent(WidgetModel dragged, WidgetModel target, int mode);
    }

    private final ScreenModel model;
    private final Supplier<WidgetModel> selected;
    private final Consumer<WidgetModel> onSelect;
    private ReparentHandler onReparent = (d, t, m) -> false;

    private final List<WidgetModel> rows = new ArrayList<>();
    private final List<Integer> depths = new ArrayList<>();

    private float scrollOffset;

    // drag state (polled)
    private boolean pressing;
    private float pressX, pressY;
    private WidgetModel pressRow;
    private boolean dragging;
    private float mouseX, mouseY;
    private WidgetModel dropTarget;
    private int dropMode;

    public TreeWidget(ScreenModel model, float x, float y, float w, float h,
                      Supplier<WidgetModel> selected, Consumer<WidgetModel> onSelect) {
        super(x, y, w, h);
        this.model = model;
        this.selected = selected;
        this.onSelect = onSelect;
    }

    public void setOnReparent(ReparentHandler h) { onReparent = h; }

    private void flatten() {
        rows.clear();
        depths.clear();
        for (WidgetModel m : model.widgets) flatten(m, 0);
    }

    private void flatten(WidgetModel m, int depth) {
        rows.add(m);
        depths.add(depth);
        for (WidgetModel c : m.children) flatten(c, depth + 1);
    }

    private float maxScroll() {
        return Math.max(0, rows.size() * ROW + 8 - height);
    }

    private int rowAt(float my) {
        int i = (int) ((my - y - 4 + scrollOffset) / ROW);
        return i >= 0 && i < rows.size() ? i : -1;
    }

    @Override
    public boolean onClick(float mouseX, float mouseY, int button) {
        if (button != 0) return false;
        flatten();
        int i = rowAt(mouseY);
        if (i >= 0) {
            pressRow = rows.get(i);
            pressing = true;
            pressX = mouseX;
            pressY = mouseY;
            onSelect.accept(pressRow);
        }
        return true;
    }

    @Override
    public boolean onScroll(float mouseX, float mouseY, double dy) {
        if (!hovered) return false;
        flatten();
        scrollOffset = Math.max(0, Math.min(maxScroll(), scrollOffset - (float) dy * 24f));
        return true;
    }

    /** Polled per tick from DesignerScreen (same pattern as CanvasWidget.pollDrag). */
    public void pollDrag(float mx, float my, boolean leftDown) {
        mouseX = mx;
        mouseY = my;
        if (!leftDown) {
            if (dragging) {
                onReparent.reparent(pressRow, dropTarget, dropMode);
            }
            pressing = false;
            dragging = false;
            pressRow = null;
            dropTarget = null;
            return;
        }
        if (!pressing) return;
        if (!dragging) {
            float dx = mx - pressX, dy = my - pressY;
            if (dx * dx + dy * dy > DRAG_THRESHOLD * DRAG_THRESHOLD) dragging = true;
            else return;
        }
        // choose the drop target under the cursor
        flatten();
        int i = rowAt(my);
        if (i >= 0) {
            WidgetModel target = rows.get(i);
            if (target != pressRow && !isDescendant(target, pressRow)) {
                dropTarget = target;
                dropMode = target.isContainer() ? DROP_INTO : DROP_AFTER;
                return;
            }
        }
        // below the rows / over empty space / invalid target: move to root
        dropTarget = null;
        dropMode = DROP_ROOT;
    }

    private static boolean isDescendant(WidgetModel maybeChild, WidgetModel ancestor) {
        for (WidgetModel p = maybeChild != null ? maybeChild.parent : null;
             p != null; p = p.parent) {
            if (p == ancestor) return true;
        }
        return false;
    }

    @Override
    protected void renderWidget() {
        flatten();
        scrollOffset = Math.max(0, Math.min(maxScroll(), scrollOffset));
        float[] bc = Theme.BORDER;
        GLUIRenderer.drawBorder(x, y, width, height, 1f, bc[0], bc[1], bc[2], bc[3]);

        WidgetModel sel = selected.get();
        float[] blue = Theme.BLUE;
        float[] tt = Theme.TEXT;
        float[] td = Theme.TEXT_DIM;
        float baseline = GLUIRenderer.getFontHeight() * 0.8f;

        // Clip rows to the tree rect (scissor ignores the modelview -- the
        // tree isn't inside a ScaleBox, so window coords are direct; save
        // and restore so a surrounding clip keeps working). MUST go through
        // the Gfx abstraction: raw glScissor/glDisable desyncs OpenGLGfx's
        // cached scissor state, which silently broke ScrollBox clipping
        // (children clipped to THIS rect on the next frame).
        net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
        int[] savedBox = new int[4];
        gfx.getScissorBox(savedBox);
        boolean scissorWas = gfx.isScissorEnabled();
        int winH = GLUIRenderer.getWindowHeight();
        gfx.setScissor(true, Math.round(x), Math.round(winH - (y + height)),
                Math.round(width), Math.round(height));

        float ry = y + 4 - scrollOffset;
        for (int i = 0; i < rows.size(); i++) {
            if (ry + ROW > y && ry < y + height) {
                WidgetModel m = rows.get(i);
                boolean dropInto = dragging && dropTarget == m && dropMode == DROP_INTO;
                if (m == sel || dropInto) {
                    GLUIRenderer.drawPanel(x + 2, ry, width - 4, ROW,
                            blue[0], blue[1], blue[2], dropInto ? 0.55f : 0.3f);
                }
                float indent = 8 + depths.get(i) * INDENT;
                String tag = m.isContainer() ? (m.type.equals("vbox") ? "[V] " : "[H] ")
                        : m.type.equals("spacer") ? "[_] " : "";
                String text = tag + m.id;
                int maxChars = (int) ((width - indent - 6) / 7f);
                if (text.length() > maxChars && maxChars > 3) {
                    text = text.substring(0, maxChars - 2) + "..";
                }
                float[] c = m.visible ? (m.isContainer() ? tt : td)
                        : new float[]{td[0], td[1], td[2], 0.4f};
                GLUIRenderer.drawText(text, x + indent, ry + baseline, c[0], c[1], c[2], c[3]);
                // insertion line for DROP_AFTER
                if (dragging && dropTarget == m && dropMode == DROP_AFTER) {
                    GLUIRenderer.drawRect(x + 4, ry + ROW - 1, width - 8, 2,
                            blue[0], blue[1], blue[2], 1f);
                }
            }
            ry += ROW;
        }
        if (rows.isEmpty()) {
            GLUIRenderer.drawText("(empty)", x + 8, ry + baseline, td[0], td[1], td[2], td[3]);
        }
        // ROOT indicator: line at the bottom edge
        if (dragging && dropMode == DROP_ROOT) {
            GLUIRenderer.drawRect(x + 4, y + height - 3, width - 8, 2, blue[0], blue[1], blue[2], 1f);
        }
        // ghost label at the cursor while dragging
        if (dragging && pressRow != null) {
            String ghost = pressRow.id;
            float gw = GLUIRenderer.getTextWidth(ghost) + 10;
            GLUIRenderer.drawPanel(mouseX + 8, mouseY - 10, gw, 18, 0.1f, 0.1f, 0.12f, 0.9f);
            GLUIRenderer.drawBorder(mouseX + 8, mouseY - 10, gw, 18, 1f, blue[0], blue[1], blue[2], 0.8f);
            GLUIRenderer.drawText(ghost, mouseX + 13, mouseY + 4, tt[0], tt[1], tt[2], tt[3]);
        }

        // draw the clipped rows BEFORE restoring the surrounding clip
        GLUIRenderer.flush();
        if (scissorWas) {
            gfx.setScissor(true, savedBox[0], savedBox[1], savedBox[2], savedBox[3]);
        } else {
            gfx.setScissor(false, 0, 0, 0, 0);
        }

        // scrollbar (unclipped)
        if (maxScroll() > 0) {
            float trackX = x + width - 4;
            GLUIRenderer.drawPanel(trackX, y, 4, height, bc[0], bc[1], bc[2], 0.4f);
            float contentH = rows.size() * ROW + 8;
            float thumbH = Math.max(16, height * height / contentH);
            float thumbY = y + (height - thumbH) * (scrollOffset / maxScroll());
            GLUIRenderer.drawPanel(trackX, thumbY, 4, thumbH, blue[0], blue[1], blue[2], 0.7f);
        }
    }
}
