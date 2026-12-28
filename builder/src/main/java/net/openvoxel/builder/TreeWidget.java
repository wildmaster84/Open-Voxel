package net.openvoxel.builder;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.widgets.Widget;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Widget hierarchy card (UMG-style): indented rows with a type dot and a
 * dim type tag, selection bar, hover fill, scrollbar. Click a row to select;
 * drag a row onto a container to reparent into it, onto a leaf to insert
 * after it, or into empty space to move it to the root.
 * Drags are polled each tick from DesignerScreen via pollDrag().
 */
public class TreeWidget extends Widget {

    private static final float ROW = 22f;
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

    private float contentTop() { return y + BuilderUi.HEADER_H + 1; }
    private float viewH() { return height - BuilderUi.HEADER_H - 1; }

    private float maxScroll() {
        return Math.max(0, rows.size() * ROW + 8 - viewH());
    }

    private int rowAt(float my) {
        if (my < contentTop()) return -1;
        int i = (int) ((my - contentTop() - 4 + scrollOffset) / ROW);
        return i >= 0 && i < rows.size() ? i : -1;
    }

    @Override
    public void update(float mx, float my) {
        super.update(mx, my);
        mouseX = mx;
        mouseY = my;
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
        scrollOffset = Math.max(0, Math.min(maxScroll(), scrollOffset - (float) dy * 26f));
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

    private static float[] dotColor(WidgetModel m) {
        if (m.isContainer()) return BuilderUi.ACCENT;
        switch (m.type) {
            case "itemslot": case "invgrid": case "pingbars": case "playerpreview":
                return BuilderUi.OK;
            default:
                return BuilderUi.DIM;
        }
    }

    @Override
    protected void renderWidget() {
        flatten();
        BuilderUi.card(x, y, width, height);
        BuilderUi.cardHeader(x, y, width, "HIERARCHY", String.valueOf(rows.size()));
        scrollOffset = Math.max(0, Math.min(maxScroll(), scrollOffset));

        float ct = contentTop();
        float vh = viewH();
        WidgetModel sel = selected.get();

        BuilderUi.Clip clip = BuilderUi.clip(x + 1, ct, width - 2, vh);

        float ry = ct + 4 - scrollOffset;
        int hoverIdx = rowAt(mouseY);
        for (int i = 0; i < rows.size(); i++) {
            if (ry + ROW > ct && ry < ct + vh) {
                WidgetModel m = rows.get(i);
                boolean isSel = m == sel;
                boolean dropInto = dragging && dropTarget == m && dropMode == DROP_INTO;
                boolean hover = i == hoverIdx && !dragging;
                BuilderUi.rowBg(x + 1, ry, width - 2, ROW, hover, isSel);

                int depth = depths.get(i);
                float indent = 10 + depth * INDENT;
                // indent guides
                for (int d = 1; d <= depth; d++) {
                    float gx = x + 10 + (d - 1) * INDENT + 4;
                    GLUIRenderer.drawPanel(gx, ry, 1, ROW,
                            BuilderUi.BORDER[0], BuilderUi.BORDER[1], BuilderUi.BORDER[2], 0.45f);
                }
                // type dot
                float[] dc = dotColor(m);
                float da = m.visible ? 1f : 0.35f;
                GLUIRenderer.drawPanel(x + indent, ry + ROW / 2f - 3, 6, 6, dc[0], dc[1], dc[2], da);

                // type tag on the right when there is room
                float tagW = BuilderUi.textW(m.type, 0.8f) + 8;
                boolean showTag = width - indent - 16 - tagW > 48;
                if (showTag) {
                    BuilderUi.textRight(m.type, x + width - 14, ry, ROW, 0.8f,
                            new float[]{BuilderUi.DIM[0], BuilderUi.DIM[1], BuilderUi.DIM[2], 0.7f});
                }
                float idMax = width - indent - 16 - (showTag ? tagW : 0);
                String id = BuilderUi.fit(m.id, idMax, 1f);
                float[] tc = m.visible
                        ? BuilderUi.TEXT
                        : new float[]{BuilderUi.DIM[0], BuilderUi.DIM[1], BuilderUi.DIM[2], 0.5f};
                BuilderUi.text(id, x + indent + 12, ry, ROW, 1f, tc);

                if (dropInto) {
                    GLUIRenderer.drawBorder(x + 3, ry + 1, width - 6, ROW - 2, 1.5f,
                            BuilderUi.ACCENT[0], BuilderUi.ACCENT[1], BuilderUi.ACCENT[2], 1f);
                }
                if (dragging && dropTarget == m && dropMode == DROP_AFTER) {
                    GLUIRenderer.drawPanel(x + 4, ry + ROW - 1, width - 8, 2,
                            BuilderUi.ACCENT[0], BuilderUi.ACCENT[1], BuilderUi.ACCENT[2], 1f);
                }
            }
            ry += ROW;
        }
        if (rows.isEmpty()) {
            BuilderUi.text("empty - add from the palette", x + 12, ct + 8, ROW, 0.85f, BuilderUi.DIM);
        }
        if (dragging && dropMode == DROP_ROOT) {
            GLUIRenderer.drawPanel(x + 4, ct + vh - 4, width - 8, 2,
                    BuilderUi.ACCENT[0], BuilderUi.ACCENT[1], BuilderUi.ACCENT[2], 1f);
        }
        BuilderUi.unclip(clip);

        // ghost label at the cursor while dragging
        if (dragging && pressRow != null) {
            String ghost = pressRow.id;
            float gw = GLUIRenderer.getTextWidth(ghost) + 14;
            GLUIRenderer.drawPanel(mouseX + 8, mouseY - 10, gw, 20, 0.06f, 0.08f, 0.12f, 0.95f);
            GLUIRenderer.drawBorder(mouseX + 8, mouseY - 10, gw, 20, 1f,
                    BuilderUi.ACCENT[0], BuilderUi.ACCENT[1], BuilderUi.ACCENT[2], 0.9f);
            BuilderUi.text(ghost, mouseX + 15, mouseY - 10, 20, 1f, BuilderUi.TEXT);
        }

        BuilderUi.scrollbar(x + width - 7, ct, vh, rows.size() * ROW + 8, scrollOffset, vh);
    }
}
