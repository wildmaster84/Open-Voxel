package net.openvoxel.builder;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.widgets.Widget;
import net.openvoxel.engine.rendering.Texture;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/**
 * The design canvas: renders the target screen (real widgets, fit-scaled)
 * plus selection chrome, and owns the edit interactions -- click-select,
 * drag-move, 8-handle resize, grid snap (4px; hold Shift for freehand).
 *
 * Clicks arrive via Screen routing (press events); drags are polled each
 * tick from DesignerScreen via pollDrag().
 */
public class CanvasWidget extends Widget {

    private static final float HANDLE = 8f;

    private final ScreenModel model;
    private final Runnable onSelectionChanged;
    private Runnable onDragStart = () -> {};

    private WidgetModel selected;

    // transform (recomputed per render)
    private float scale = 1f, originX, originY;

    // model -> live widget from the last render (arranged bounds for boxed children)
    private final java.util.Map<WidgetModel, Widget> widgetMap = new java.util.IdentityHashMap<>();
    private net.openvoxel.engine.ui.widgets.ScaleBox previewRoot;

    // scroll offsets survive the per-frame preview rebuild, keyed by model
    private final java.util.Map<WidgetModel, Float> scrollOffsets = new java.util.IdentityHashMap<>();

    // backdrop (in-game reference shot), cached; reloaded only when path changes
    private Texture backdropTex;
    private String backdropPath = "";
    private java.util.function.Consumer<String> statusSink = s -> {};

    // drag state
    private enum Drag { NONE, MOVE, RESIZE }
    private Drag drag = Drag.NONE;
    private int dragHandle = -1;
    /** Press inside the current selection: drag it, but a click without
     *  movement still re-selects the topmost widget under the cursor. */
    private boolean pendingReselect;
    private boolean pendingMoved;
    private float pressX, pressY;
    /** Screen px the mouse must travel before a press counts as a drag. */
    private static final float DRAG_THRESHOLD = 3f;
    private float grabDX, grabDY;
    private float origX, origY, origW, origH;
    private float mouseX, mouseY;

    public CanvasWidget(ScreenModel model, float x, float y, float w, float h,
                        Runnable onSelectionChanged) {
        super(x, y, w, h);
        this.model = model;
        this.onSelectionChanged = onSelectionChanged;
    }

    public WidgetModel getSelected() { return selected; }

    /** Current fit zoom, as a whole percent (for the canvas toolbar readout). */
    public int zoomPercent() { return Math.round(scale * 100f); }

    @Override
    public void update(float mx, float my) {
        super.update(mx, my);
        mouseX = mx;
        mouseY = my;
    }

    /** Fired once when a move/resize drag begins (history hook). */
    public void setOnDragStart(Runnable r) { onDragStart = r; }

    public void setStatusSink(java.util.function.Consumer<String> sink) { statusSink = sink; }

    public void select(WidgetModel m) {
        if (selected == m) return;
        selected = m;
        drag = Drag.NONE;
        onSelectionChanged.run();
    }

    private boolean selectionValid() {
        if (selected == null) return false;
        return containsIn(model.widgets, selected);
    }

    private static boolean containsIn(java.util.List<WidgetModel> list, WidgetModel m) {
        for (WidgetModel w : list) {
            if (w == m) return true;
            if (containsIn(w.children, m)) return true;
        }
        return false;
    }

    private void updateTransform() {
        // 30px margin leaves room for the size/zoom label above the frame
        scale = Math.min((width - 30) / model.designW, (height - 30) / model.designH);
        originX = x + (width - model.designW * scale) / 2f;
        originY = y + (height - model.designH * scale) / 2f + 6f;
    }

    private float toDesignX(float sx) { return (sx - originX) / scale; }
    private float toDesignY(float sy) { return (sy - originY) / scale; }
    private float scrX(float dx) { return originX + dx * scale; }
    private float scrY(float dy) { return originY + dy * scale; }

    private float grid() { return Math.max(1f, model.gridSize); }

    private void syncBackdrop() {
        String want = model.backdrop.trim();
        if (want.equals(backdropPath)) return;
        if (backdropTex != null) {
            backdropTex.cleanup();
            backdropTex = null;
        }
        backdropPath = want;
        if (want.isEmpty()) return;
        try {
            backdropTex = new Texture(want);
            statusSink.accept("backdrop " + backdropTex.getWidth() + "x" + backdropTex.getHeight());
        } catch (RuntimeException e) {
            backdropTex = null; // bad path: cached as failed until the path changes
            statusSink.accept("backdrop not found: " + want);
        }
    }

    private float snap(float v) {
        float g = grid();
        return Math.round(v / g) * g;
    }

    // ---------------------------------------------------------------- render

    @Override
    protected void renderWidget() {
        updateTransform();
        if (!selectionValid()) select(null);

        float dw = model.designW * scale, dh = model.designH * scale;

        // canvas card: sunken backdrop with a faint dot grid
        GLUIRenderer.drawPanel(x, y, width, height,
                Theme.SUNKEN[0], Theme.SUNKEN[1], Theme.SUNKEN[2], Theme.SUNKEN[3]);
        float[] dot = Theme.BORDER;
        for (float gx = x + 12; gx < x + width - 4; gx += 24) {
            for (float gy = y + 12; gy < y + height - 4; gy += 24) {
                GLUIRenderer.drawPanel(gx, gy, 1, 1, dot[0], dot[1], dot[2], 0.35f);
            }
        }

        // frame drop shadow, then the design surface
        GLUIRenderer.drawPanel(originX + 5, originY + 6, dw, dh, 0f, 0f, 0f, 0.30f);
        GLUIRenderer.drawPanel(originX, originY, dw, dh,
                Theme.BG[0], Theme.BG[1], Theme.BG[2], Theme.BG[3]);

        // backdrop (in-game reference shot) under everything else
        syncBackdrop();
        if (backdropTex != null) {
            backdropTex.bind();
            // screenshots are big; NEAREST (engine default) looks crunchy downscaled
            GL11.glTexParameteri(GL30.GL_TEXTURE_2D, GL30.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL30.GL_TEXTURE_2D, GL30.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            // aspect-fit inside the design area: stretching a 4:3 shot onto
            // the 16:9 canvas would make every size judgment wrong
            float tw = backdropTex.getWidth(), th = backdropTex.getHeight();
            float bs = Math.min(dw / tw, dh / th);
            float bw = tw * bs, bh = th * bs;
            GLUIRenderer.drawTextured(originX + (dw - bw) / 2f, originY + (dh - bh) / 2f, bw, bh);
        }

        // grid
        float gs = grid() * scale;
        if (gs >= 3f) {
            float[] gl = Theme.BORDER;
            for (float gx = originX + gs; gx < originX + dw - 1; gx += gs) {
                GLUIRenderer.drawPanel(gx, originY, 1, dh, gl[0], gl[1], gl[2], 0.10f);
            }
            for (float gy = originY + gs; gy < originY + dh - 1; gy += gs) {
                GLUIRenderer.drawPanel(originX, gy, dw, 1, gl[0], gl[1], gl[2], 0.10f);
            }
        }

        // center guides
        float[] g = Theme.BORDER;
        GLUIRenderer.drawPanel(originX + dw / 2f, originY, 1, dh, g[0], g[1], g[2], 0.25f);
        GLUIRenderer.drawPanel(originX, originY + dh / 2f, dw, 1, g[0], g[1], g[2], 0.25f);

        // the real widgets under a ScaleBox: design space, GL-scaled (text too),
        // pixel-identical to what the exported screen renders at runtime
        widgetMap.clear();
        previewRoot = new net.openvoxel.engine.ui.widgets.ScaleBox(
                originX, originY, dw, dh, model.designW, model.designH);
        for (WidgetModel m : model.widgets) {
            if (!m.visible) continue;
            previewRoot.addChild(WidgetFactory.create(m, 0, 0, 1f, widgetMap));
        }
        applyScrollOffsets(model.widgets);
        previewRoot.render();

        GLUIRenderer.drawBorder(originX, originY, dw, dh, 1f, g[0], g[1], g[2], g[3]);

        // frame caption: design size (left) and zoom (right)
        BuilderUi.text((int) model.designW + " x " + (int) model.designH,
                originX, originY - 24f, 20f, 0.8f, BuilderUi.DIM);
        BuilderUi.textRight(zoomPercent() + "%", originX + dw, originY - 24f, 20f, 0.8f, BuilderUi.DIM);

        // hover outline for the widget under the cursor (not while dragging)
        if (drag == Drag.NONE && mouseX >= x && mouseX <= x + width
                && mouseY >= y && mouseY <= y + height) {
            WidgetModel hover = hitIn(model.widgets, mouseX, mouseY);
            if (hover != null && hover != selected) {
                float[] hb = boundsOf(hover);
                float[] ac = Theme.BLUE;
                GLUIRenderer.drawBorder(hb[0], hb[1], hb[2], hb[3], 1f, ac[0], ac[1], ac[2], 0.45f);
            }
        }

        // selection chrome (arranged bounds; drag handles only at canvas level)
        if (selected != null) {
            float[] sb = boundsOf(selected);
            float sx = sb[0], sy = sb[1], sw = sb[2], sh = sb[3];
            float[] b = Theme.BLUE;
            GLUIRenderer.drawBorder(sx, sy, sw, sh, 1.5f, b[0], b[1], b[2], b[3]);
            if (freePositioned(selected)) { // box slot children are sized by layout
                for (int i = 0; i < 8; i++) {
                    float hx = handleCX(i, sx, sw) - HANDLE / 2f;
                    float hy = handleCY(i, sy, sh) - HANDLE / 2f;
                    GLUIRenderer.drawPanel(hx - 1, hy - 1, HANDLE + 2, HANDLE + 2,
                            0.04f, 0.05f, 0.08f, 1f);
                    GLUIRenderer.drawPanel(hx, hy, HANDLE, HANDLE, b[0], b[1], b[2], b[3]);
                }
            }
            // live size badge
            String badge = Math.round(selected.width) + " x " + Math.round(selected.height);
            float bw = BuilderUi.textW(badge, 0.85f) + 12f;
            float bx = Math.max(x + 6f, Math.min(sx + sw - bw, x + width - bw - 6f));
            float by = sy + sh + 5f;
            if (by + 18f > y + height - 4f) by = sy - 23f;
            if (by < y + 4f) by = sy + 5f;
            GLUIRenderer.drawPanel(bx, by, bw, 18f, 0.05f, 0.07f, 0.11f, 0.95f);
            GLUIRenderer.drawBorder(bx, by, bw, 18f, 1f, b[0], b[1], b[2], 0.8f);
            BuilderUi.text(badge, bx + 6f, by, 18f, 0.85f, BuilderUi.TEXT);
        }

        if (model.widgets.isEmpty()) {
            String h1 = "Empty screen";
            String h2 = "Add widgets from the palette on the left";
            BuilderUi.text(h1, originX + (dw - BuilderUi.textW(h1, 1f)) / 2f, originY + dh / 2f - 22f,
                    22f, 1f, BuilderUi.DIM);
            BuilderUi.text(h2, originX + (dw - BuilderUi.textW(h2, 0.85f)) / 2f, originY + dh / 2f,
                    20f, 0.85f, new float[]{BuilderUi.DIM[0], BuilderUi.DIM[1], BuilderUi.DIM[2], 0.7f});
        }
    }

    // ------------------------------------------------------------- interact

    @Override
    public boolean onClick(float mouseX, float mouseY, int button) {
        updateTransform();
        if (button == 1) { select(null); return true; } // right-click: deselect
        if (button != 0) return false;

        // 1) resize handles of current selection (free-positioned widgets only)
        if (selected != null && freePositioned(selected)) {
            float[] sb = boundsOf(selected);
            float sx = sb[0], sy = sb[1], sw = sb[2], sh = sb[3];
            for (int i = 0; i < 8; i++) {
                float hx = handleCX(i, sx, sw), hy = handleCY(i, sy, sh);
                if (Math.abs(mouseX - hx) <= HANDLE / 2f + 2 && Math.abs(mouseY - hy) <= HANDLE / 2f + 2) {
                    onDragStart.run();
                    drag = Drag.RESIZE;
                    dragHandle = i;
                    origX = selected.x; origY = selected.y;
                    origW = selected.width; origH = selected.height;
                    return true;
                }
            }
        }

        if (selected != null && freePositioned(selected)) {
            float[] sb = boundsOf(selected);
            if (mouseX >= sb[0] && mouseX <= sb[0] + sb[2]
                    && mouseY >= sb[1] && mouseY <= sb[1] + sb[3]) {
                // 1.5) press inside the CURRENT selection drags it. This is
                // what makes duplicate-then-drag work, and lets panels be
                // dragged even when their children (or a later-in-list
                // widget) cover them. A click WITHOUT movement falls
                // through on release and re-selects the topmost widget
                // under the cursor, so children stay reachable.
                drag = Drag.MOVE;
                grabDX = toDesignX(mouseX) - selected.x;
                grabDY = toDesignY(mouseY) - selected.y;
                pendingReselect = true;
                pendingMoved = false;
                pressX = mouseX; pressY = mouseY;
                return true;
            }
        }

        // 2) recursive hit test at ARRANGED positions, top-most first
        WidgetModel hit = hitIn(model.widgets, mouseX, mouseY);
        if (hit != null) {
            select(hit);
            if (freePositioned(hit)) { // root + panel canvas children drag-move
                float dx = toDesignX(mouseX), dy = toDesignY(mouseY);
                onDragStart.run();
                drag = Drag.MOVE;
                grabDX = dx - hit.x;
                grabDY = dy - hit.y;
            }
            return true;
        }

        select(null);
        return true; // the canvas owns every click inside it
    }

    /** Root widgets and panel canvas children own their position; box slot
     *  children are positioned by layout and can't be dragged. */
    private static boolean freePositioned(WidgetModel m) {
        return m.parent == null || m.parent.isCanvasContainer();
    }

    private WidgetModel hitIn(java.util.List<WidgetModel> list, float sx, float sy) {
        for (int i = list.size() - 1; i >= 0; i--) {
            WidgetModel m = list.get(i);
            if (!m.visible) continue;
            if (m.isContainer()) {
                WidgetModel inner = hitIn(m.children, sx, sy);
                if (inner != null) return inner;
            }
            float[] r = boundsOf(m);
            if (sx >= r[0] && sx <= r[0] + r[2] && sy >= r[1] && sy <= r[1] + r[3]) return m;
        }
        return null;
    }

    /** Screen-space bounds: arranged position from the last render when
     *  available (box children), model rect otherwise. */
    private float[] boundsOf(WidgetModel m) {
        Widget w = widgetMap.get(m);
        if (w != null) {
            // widgets live in design space under the ScaleBox; map to screen
            if (previewRoot != null) {
                float ps = previewRoot.getScale();
                return new float[]{previewRoot.getOffsetX() + w.getX() * ps,
                                   previewRoot.getOffsetY() + w.getY() * ps,
                                   w.getWidth() * ps, w.getHeight() * ps};
            }
            return new float[]{w.getX(), w.getY(), w.getWidth(), w.getHeight()};
        }
        return new float[]{scrX(m.x), scrY(m.y), m.width * scale, m.height * scale};
    }

    @Override
    public boolean onScroll(float mouseX, float mouseY, double dy) {
        if (previewRoot != null && previewRoot.onScroll(mouseX, mouseY, dy)) {
            captureScrollOffsets(model.widgets);
            return true;
        }
        return false;
    }

    /** Live widget scroll offsets -> persistent map (after a scroll event). */
    private void captureScrollOffsets(java.util.List<WidgetModel> list) {
        for (WidgetModel m : list) {
            if (m.type.equals("scrollbox")) {
                Widget w = widgetMap.get(m);
                if (w instanceof net.openvoxel.engine.ui.widgets.ScrollBox) {
                    scrollOffsets.put(m, ((net.openvoxel.engine.ui.widgets.ScrollBox) w).getScrollOffset());
                }
            }
            if (m.isContainer()) captureScrollOffsets(m.children);
        }
    }

    /** Persistent map -> freshly created preview widgets (before render). */
    private void applyScrollOffsets(java.util.List<WidgetModel> list) {
        for (WidgetModel m : list) {
            if (m.type.equals("scrollbox")) {
                Float off = scrollOffsets.get(m);
                Widget w = widgetMap.get(m);
                if (off != null && w instanceof net.openvoxel.engine.ui.widgets.ScrollBox) {
                    ((net.openvoxel.engine.ui.widgets.ScrollBox) w).scrollTo(off);
                }
            }
            if (m.isContainer()) applyScrollOffsets(m.children);
        }
    }

    /** Called every tick by DesignerScreen with absolute mouse state. */
    public void pollDrag(float mouseX, float mouseY, boolean leftDown, boolean shiftHeld) {
        updateTransform();
        if (!leftDown) {
            boolean wasPendingClick = pendingReselect && !pendingMoved;
            drag = Drag.NONE;
            pendingReselect = false;
            if (wasPendingClick && selected != null) {
                // clean click inside the selection: re-select the topmost
                // widget under the cursor (children stay reachable)
                WidgetModel hit = hitIn(model.widgets, mouseX, mouseY);
                if (hit != null && hit != selected) select(hit);
            }
            return;
        }
        if (selected == null) return;
        float dx = toDesignX(mouseX), dy = toDesignY(mouseY);

        if (drag == Drag.MOVE) {
            if (pendingReselect && !pendingMoved) {
                if (Math.abs(mouseX - pressX) < DRAG_THRESHOLD
                        && Math.abs(mouseY - pressY) < DRAG_THRESHOLD) return;
                pendingMoved = true;
                onDragStart.run(); // history commit once real movement begins
            }
            float nx = dx - grabDX, ny = dy - grabDY;
            if (!shiftHeld) { nx = snap(nx); ny = snap(ny); }
            if (nx != selected.x || ny != selected.y) {
                // panels carry their canvas children along
                if (selected.isCanvasContainer()) {
                    WidgetModel.translateCanvasTree(selected, nx - selected.x, ny - selected.y);
                }
                selected.x = nx; selected.y = ny;
                onSelectionChanged.run(); // inspector shows live position
            }
        } else if (drag == Drag.RESIZE) {
            float nx = origX, ny = origY, nw = origW, nh = origH;
            // handles: 0=TL 1=TC 2=TR / 3=CL 4=CR / 5=BL 6=BC 7=BR
            switch (dragHandle) {
                case 0: nx = dx; ny = dy; nw = origX + origW - dx; nh = origY + origH - dy; break;
                case 1: ny = dy; nh = origY + origH - dy; break;
                case 2: ny = dy; nw = dx - origX; nh = origY + origH - dy; break;
                case 3: nx = dx; nw = origX + origW - dx; break;
                case 4: nw = dx - origX; break;
                case 5: nx = dx; nw = origX + origW - dx; nh = dy - origY; break;
                case 6: nh = dy - origY; break;
                case 7: nw = dx - origX; nh = dy - origY; break;
                default: break;
            }
            if (!shiftHeld) {
                nw = snap(nw); nh = snap(nh);
                if (dragHandle == 0 || dragHandle == 3 || dragHandle == 5) nx = snap(origX + origW - nw);
                if (dragHandle == 0 || dragHandle == 1 || dragHandle == 2) ny = snap(origY + origH - nh);
            }
            // images keep their source aspect: derive one dimension from the other
            if (selected.type.equals("image")) {
                Widget w = widgetMap.get(selected);
                if (w instanceof net.openvoxel.engine.ui.widgets.Image) {
                    net.openvoxel.engine.ui.widgets.Image im = (net.openvoxel.engine.ui.widgets.Image) w;
                    float aspect = im.getNativeWidth() / (float) im.getNativeHeight();
                    if (dragHandle == 1 || dragHandle == 6) nw = nh * aspect; // top/bottom edge
                    else nh = nw / aspect;                                  // corners + side edges
                    if (dragHandle == 0 || dragHandle == 3 || dragHandle == 5) nx = origX + origW - nw;
                    if (dragHandle == 0 || dragHandle == 1 || dragHandle == 2) ny = origY + origH - nh;
                }
            }
            if (nw >= grid() && nh >= grid()) {
                // panels scale their canvas children proportionally
        if (selected.isCanvasContainer() && selected.width > 0 && selected.height > 0
                        && (nw != selected.width || nh != selected.height || nx != selected.x || ny != selected.y)) {
                    WidgetModel.scaleCanvasTree(selected, selected.x, selected.y, nx, ny,
                            nw / selected.width, nh / selected.height);
                }
                selected.x = nx; selected.y = ny;
                selected.width = nw; selected.height = nh;
                onSelectionChanged.run();
            }
        }
    }

    // ------------------------------------------------------------- handles

    private static float handleCX(int i, float sx, float sw) {
        switch (i) {
            case 0: case 3: case 5: return sx;
            case 1: case 6: return sx + sw / 2f;
            default: return sx + sw;
        }
    }

    private static float handleCY(int i, float sy, float sh) {
        switch (i) {
            case 0: case 1: case 2: return sy;
            case 3: case 4: return sy + sh / 2f;
            default: return sy + sh;
        }
    }
}
