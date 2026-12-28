package net.openvoxel.builder;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.UIManager;
import net.openvoxel.engine.ui.widgets.Label;
import net.openvoxel.engine.ui.widgets.Screen;
import net.openvoxel.engine.ui.widgets.TextField;
import net.openvoxel.engine.ui.widgets.Widget;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Path;

/**
 * The builder's root screen. Layout (UMG/Unity-style dock):
 *
 *   +--------------------------------------------------------------+
 *   | brand | name | New Open Import Save | Export Java/Plugin | W x H |
 *   +-----------+------------------------------------+-------------+
 *   | HIERARCHY |                                    |             |
 *   | (flex)    |            CANVAS                  | INSPECTOR   |
 *   +-----------+                                    | (full       |
 *   | PALETTE   |                                    |  height)    |
 *   | (scroll)  +------------------------------------+             |
 *   |           | align/z-order/grid/backdrop  zoom  |             |
 *   +-----------+------------------------------------+-------------+
 *   | status dot  message        warning        key hints          |
 *   +--------------------------------------------------------------+
 *
 * Canvas, tree, palette and inspector are persistent instances so
 * selection/scroll survive window resizes.
 */
public class DesignerScreen extends Screen {

    private static final float TOP_H = 48f;
    private static final float STATUS_H = 26f;
    private static final float LEFT_W = 252f;
    private static final float RIGHT_W = 316f;
    private static final float GAP = 8f;
    private static final float TOOLBAR_H = 34f;

    private final ScreenModel model = new ScreenModel();
    private final CanvasWidget canvas;
    private final InspectorWidget inspector;
    private final TreeWidget tree;
    private PaletteWidget palette;
    private final History history = new History();
    private TextField nameField;
    private TextField gridField;
    private TextField backdropField;
    private TextField designWField;
    private TextField designHField;
    private Label statusLabel;
    private Label warningLabel;
    private String statusText = "ready";

    public DesignerScreen(int width, int height) {
        super(width, height);
        canvas = new CanvasWidget(model, 0, 0, 100, 100, this::onSelectionChanged);
        canvas.setOnDragStart(() -> history.commit(model));
        canvas.setStatusSink(this::setStatus);
        inspector = new InspectorWidget(0, 0, 100, 100, canvas::getSelected, this::setStatus);
        // Image import: pasted absolute paths are copied into the project's
        // assets/ folder and the src is rewritten to the relative copy.
        inspector.setSrcImporter(path -> {
            try {
                syncName();
                updateAssetRoot();
                return ProjectStore.importImage(path, model.name);
            } catch (IOException e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        });
        tree = new TreeWidget(model, 0, 0, 100, 100, canvas::getSelected, m -> canvas.select(m));
        tree.setOnReparent(this::doReparent);
    }

    // ------------------------------------------------------------ layout

    @Override
    protected void build(float w, float h) {
        // background chrome first so it renders underneath everything
        add(new Chrome(w, h));

        buildTopBar(w);

        float bodyTop = TOP_H + GAP;
        float bodyH = h - STATUS_H - GAP - bodyTop;

        // left column: hierarchy (flex) + palette (~40%, clamped)
        float paletteH = Math.max(220f, Math.min(380f, bodyH * 0.45f));
        float treeH = bodyH - paletteH - GAP;
        tree.setBounds(GAP, bodyTop, LEFT_W, treeH);
        add(tree);
        palette = add(new PaletteWidget(GAP, bodyTop + treeH + GAP, LEFT_W, paletteH, this::addWidget));

        // center: canvas + its toolbar strip
        float cx = GAP + LEFT_W + GAP;
        float cw = w - cx - RIGHT_W - GAP * 2f;
        float canvasH = bodyH - TOOLBAR_H - GAP;
        canvas.setBounds(cx, bodyTop, cw, canvasH);
        add(canvas);
        buildCanvasToolbar(cx, bodyTop + canvasH + GAP, cw);

        // right: inspector, full body height
        inspector.setBounds(w - RIGHT_W - GAP, bodyTop, RIGHT_W, bodyH);
        add(inspector);

        buildStatusBar(w, h);
    }

    private void buildTopBar(float w) {
        float tx = 148f;
        nameField = add(new TextField(tx, 11f, 170f, 26f, "screen name"));
        nameField.setText(model.name);
        tx += 170f + 18f;

        tx = flatButton(tx, 11f, "New", this::doNew);
        tx = flatButton(tx, 11f, "Open", this::doOpen);
        tx = flatButton(tx, 11f, "Import", this::doImport);
        tx = flatButton(tx, 11f, "Save", this::doSave);
        tx += 12f;
        tx = accentButton(tx, 11f, "Export Java", this::doExport);
        tx = accentButton(tx, 11f, "Export Plugin", this::doExportPlugin);

        // design size docked to the right edge: DESIGN  [w] x [h]
        float rx = w - 12f;
        designHField = add(new TextField(rx - 56f, 11f, 56f, 26f, "h"));
        designHField.setText(String.valueOf((int) model.designH));
        rx -= 56f + 4f;
        add(new Label(rx, 29f, "x")).align(Label.ALIGN_RIGHT)
                .color(BuilderUi.DIM[0], BuilderUi.DIM[1], BuilderUi.DIM[2], BuilderUi.DIM[3]);
        rx -= 12f;
        designWField = add(new TextField(rx - 56f, 11f, 56f, 26f, "w"));
        designWField.setText(String.valueOf((int) model.designW));
        rx -= 56f + 12f;
        add(new Label(rx, 29f, "DESIGN")).align(Label.ALIGN_RIGHT).textScale(0.85f)
                .color(BuilderUi.DIM[0], BuilderUi.DIM[1], BuilderUi.DIM[2], BuilderUi.DIM[3]);
    }

    private void buildCanvasToolbar(float bx, float by, float bw) {
        float cy = by + (TOOLBAR_H - 24f) / 2f;
        float cur = bx + 10f;

        cur = caption(cur, by, "ALIGN") + 6f;
        String[][] alignH = {{"L", "l"}, {"C", "hc"}, {"R", "r"}};
        for (String[] a : alignH) {
            final String mode = a[1];
            add(new UiButton(cur, cy, 24f, 24f, a[0], UiButton.TOOL, () -> alignSelected(mode)));
            cur += 26f;
        }
        cur += 4f;
        String[][] alignV = {{"T", "t"}, {"M", "vc"}, {"B", "b"}};
        for (String[] a : alignV) {
            final String mode = a[1];
            add(new UiButton(cur, cy, 24f, 24f, a[0], UiButton.TOOL, () -> alignSelected(mode)));
            cur += 26f;
        }

        cur += 14f;
        cur = toolButton(cur, cy, "Raise", () -> reorder(true));
        cur = toolButton(cur, cy, "Lower", () -> reorder(false));

        cur += 14f;
        cur = caption(cur, by, "GRID") + 6f;
        gridField = add(new TextField(cur, cy, 44f, 24f, "grid"));
        gridField.setText(String.valueOf((int) model.gridSize));
        cur += 44f + 14f;

        cur = caption(cur, by, "BACKDROP") + 6f;
        float zoomW = 64f;
        float fw = Math.max(80f, bx + bw - 10f - zoomW - cur);
        backdropField = add(new TextField(cur, cy, fw, 24f, "backdrop image (in-game shot)"));
        backdropField.maxLength(256);
        backdropField.setText(model.backdrop);
    }

    private void buildStatusBar(float w, float h) {
        float top = h - STATUS_H;
        float baseline = top + (STATUS_H - 18f) / 2f + 18f * 0.75f;
        statusLabel = add(new Label(26f, baseline, statusText));
        statusLabel.color(BuilderUi.DIM[0], BuilderUi.DIM[1], BuilderUi.DIM[2], BuilderUi.DIM[3]);
        // persistent model-validation warning (duplicate itemslot slotIds);
        // kept current by onTick, unlike the transient status line
        warningLabel = add(new Label(340f, baseline, warningText));
        warningLabel.color(BuilderUi.WARN[0], BuilderUi.WARN[1], BuilderUi.WARN[2], BuilderUi.WARN[3]);

        String hints = "Ctrl+S save   Ctrl+Z/Y undo   Ctrl+D dup   Del remove   Arrows nudge   Esc parent";
        float hw = GLUIRenderer.getTextWidth(hints);
        add(new Label(w - hw - 14f, baseline, hints))
                .color(BuilderUi.DIM[0], BuilderUi.DIM[1], BuilderUi.DIM[2], BuilderUi.DIM[3]);
    }

    /** Small dim uppercase caption; returns the x just past it. */
    private float caption(float x, float topY, String text) {
        float th = GLUIRenderer.getFontHeight() * 0.85f;
        float baseline = topY + (TOOLBAR_H - th) / 2f + th * 0.75f;
        add(new Label(x, baseline, text)).textScale(0.85f)
                .color(BuilderUi.DIM[0], BuilderUi.DIM[1], BuilderUi.DIM[2], 0.8f);
        return x + GLUIRenderer.getTextWidth(text) * 0.85f;
    }

    private float flatButton(float x, float y, String label, Runnable action) {
        float bw = UiButton.flatWidth(label);
        add(new UiButton(x, y, bw, 26f, label, UiButton.FLAT, action));
        return x + bw + 4f;
    }

    private float accentButton(float x, float y, String label, Runnable action) {
        float bw = UiButton.flatWidth(label);
        add(new UiButton(x, y, bw, 26f, label, UiButton.ACCENT, action));
        return x + bw + 4f;
    }

    private float toolButton(float x, float y, String label, Runnable action) {
        float bw = UiButton.flatWidth(label);
        add(new UiButton(x, y, bw, 24f, label, UiButton.FLAT, action));
        return x + bw + 4f;
    }

    /**
     * Static window chrome drawn under the interactive widgets: top bar,
     * brand mark, canvas toolbar card, status bar strip and dot.
     */
    private final class Chrome extends Widget {
        Chrome(float w, float h) { super(0, 0, w, h); }

        @Override
        protected void renderWidget() {
            // top bar
            GLUIRenderer.drawPanel(0, 0, width, TOP_H,
                    BuilderUi.HEAD_BG[0], BuilderUi.HEAD_BG[1], BuilderUi.HEAD_BG[2], BuilderUi.HEAD_BG[3]);
            BuilderUi.dividerH(0, TOP_H - 1f, width);
            GLUIRenderer.drawPanel(12f, 14f, 3f, 20f,
                    BuilderUi.ACCENT[0], BuilderUi.ACCENT[1], BuilderUi.ACCENT[2], 1f);
            BuilderUi.text("UI BUILDER", 22f, 0f, TOP_H, 1f, BuilderUi.TEXT);
            BuilderUi.dividerV(136f, 12f, TOP_H - 24f);

            // canvas toolbar card + zoom readout
            float bodyTop = TOP_H + GAP;
            float bodyH = height - STATUS_H - GAP - bodyTop;
            float cx = GAP + LEFT_W + GAP;
            float cw = width - cx - RIGHT_W - GAP * 2f;
            float canvasH = bodyH - TOOLBAR_H - GAP;
            float tbY = bodyTop + canvasH + GAP;
            BuilderUi.card(cx, tbY, cw, TOOLBAR_H);
            BuilderUi.textRight(canvas.zoomPercent() + "%", cx + cw - 10f, tbY, TOOLBAR_H, 0.85f,
                    BuilderUi.DIM);

            // status bar strip + status dot
            float sy = height - STATUS_H;
            GLUIRenderer.drawPanel(0, sy, width, STATUS_H,
                    BuilderUi.HEAD_BG[0], BuilderUi.HEAD_BG[1], BuilderUi.HEAD_BG[2], BuilderUi.HEAD_BG[3]);
            BuilderUi.dividerH(0, sy, width);
            GLUIRenderer.drawPanel(12f, sy + (STATUS_H - 6f) / 2f, 6f, 6f,
                    BuilderUi.OK[0], BuilderUi.OK[1], BuilderUi.OK[2], 1f);
        }
    }

    // ------------------------------------------------------------ actions

    /** Apply inspector edits; push an undo entry only if something changed. */
    private void applyInspector() {
        String before = model.toJson().toString();
        inspector.applyAll();
        if (!before.equals(model.toJson().toString())) {
            history.push(before);
        }
    }

    private void addWidget(String type) {
        applyInspector();
        history.commit(model);
        WidgetModel sel = canvas.getSelected();
        if (sel != null && sel.isContainer()) {
            // UMG flow: + while a container is selected nests the new widget in it
            boolean intoCanvas = sel.isCanvasContainer();
            WidgetModel child = WidgetModel.create(type, model.uniqueId(type),
                    intoCanvas ? sel.x + 12 : 0, intoCanvas ? sel.y + 12 : 0);
            child.parent = sel;
            sel.children.add(child);
            canvas.select(child);
            setStatus("added " + child.id + " into " + sel.id);
            return;
        }
        WidgetModel m = model.addDefault(type);
        canvas.select(m);
        setStatus("added " + m.id);
    }

    private void doNew() {
        applyInspector();
        model.copyFrom(new ScreenModel());
        history.clear();
        canvas.select(null);
        if (nameField != null) nameField.setText(model.name);
        if (backdropField != null) backdropField.setText(model.backdrop);
        refreshDesignSizeFields();
        setStatus("new screen");
    }

    private void doOpen() {
        java.util.List<String> projects = ProjectStore.listProjects();
        if (projects.isEmpty()) {
            setStatus("no projects in " + ProjectStore.root().toAbsolutePath());
            return;
        }
        UIManager.get().openGUI(new OpenDialog(windowWidth, windowHeight, projects, this::loadProject));
    }

    private void doImport() {
        UIManager.get().openGUI(new ImportDialog(windowWidth, windowHeight, this::onImported));
    }

    /** Imported screen -> current model, and immediately saved as a project
     *  so the .uibuild.json exists again (the whole point of importing). */
    private void onImported(JavaImporter.Result r) {
        applyInspector();
        model.copyFrom(r.model);
        history.clear();
        canvas.select(null);
        if (nameField != null) nameField.setText(model.name);
        if (backdropField != null) backdropField.setText(model.backdrop);
        refreshDesignSizeFields();
        try {
            ProjectStore.save(model);
            setStatus("imported " + model.name + "; project saved"
                    + (r.warnings.isEmpty() ? "" : " (" + r.warnings.size() + " skipped, see log)"));
        } catch (IOException e) {
            setStatus("imported " + model.name + " but save failed: " + e.getMessage());
        }
        for (String warn : r.warnings) System.out.println("[import] " + warn);
    }

    public void loadProject(String name) {
        try {
            ScreenModel loaded = ProjectStore.load(name);
            model.copyFrom(loaded);
            history.clear();
            canvas.select(null);
            if (nameField != null) nameField.setText(model.name);
            if (backdropField != null) backdropField.setText(model.backdrop);
            refreshDesignSizeFields();
            updateAssetRoot();
            setStatus("loaded " + name);
        } catch (IOException e) {
            setStatus("load failed: " + e.getMessage());
        }
    }

    private void doSave() {
        applyInspector();
        syncName();
        try {
            Path p = ProjectStore.save(model);
            updateAssetRoot();
            setStatus("saved " + p);
        } catch (IOException e) {
            setStatus("save failed: " + e.getMessage());
        }
    }

    private void doExport() {
        applyInspector();
        syncName();
        try {
            Path p = ProjectStore.exportJava(model);
            setStatus("exported " + p);
        } catch (IOException e) {
            setStatus("export failed: " + e.getMessage());
        }
    }

    private void doExportPlugin() {
        applyInspector();
        syncName();
        try {
            Path p = ProjectStore.exportPlugin(model);
            setStatus("exported plugin ui " + p);
        } catch (IOException e) {
            setStatus("export failed: " + e.getMessage());
        }
    }

    private void syncName() {
        if (nameField != null && !nameField.getText().trim().isEmpty()) {
            model.name = nameField.getText().trim();
        }
    }

    /** Points the engine's asset resolver at this project's directory so
     *  imported images (assets/...) render in the preview. */
    private void updateAssetRoot() {
        if (model.name != null && !model.name.trim().isEmpty()) {
            net.openvoxel.engine.rendering.Texture.setAssetCacheRoot(
                    ProjectStore.projectDir(model.name).toFile());
        }
    }

    private void syncGrid() {
        if (gridField == null) return;
        try {
            float gv = Float.parseFloat(gridField.getText().trim());
            if (gv >= 1f && gv <= 128f && gv != model.gridSize) model.gridSize = gv;
        } catch (NumberFormatException ignored) {}
    }

    private void syncDesignSize() {
        if (designWField == null || designHField == null) return;
        try {
            float dw = Float.parseFloat(designWField.getText().trim());
            float dh = Float.parseFloat(designHField.getText().trim());
            if (dw >= 320 && dw <= 7680 && dh >= 240 && dh <= 4320) {
                model.designW = dw;
                model.designH = dh;
            }
        } catch (NumberFormatException ignored) {}
    }

    private void refreshDesignSizeFields() {
        if (designWField != null) designWField.setText(String.valueOf((int) model.designW));
        if (designHField != null) designHField.setText(String.valueOf((int) model.designH));
    }

    private void alignSelected(String a) {
        WidgetModel sel = canvas.getSelected();
        if (sel == null) { setStatus("select a widget first"); return; }
        applyInspector();
        history.commit(model);
        switch (a) {
            case "l":  sel.x = 0; break;
            case "hc": sel.x = (model.designW - sel.width) / 2f; break;
            case "r":  sel.x = model.designW - sel.width; break;
            case "t":  sel.y = 0; break;
            case "vc": sel.y = (model.designH - sel.height) / 2f; break;
            case "b":  sel.y = model.designH - sel.height; break;
            default: return;
        }
        inspector.rebind();
        setStatus("aligned");
    }

    private void reorder(boolean raise) {
        WidgetModel sel = canvas.getSelected();
        if (sel == null) { setStatus("select a widget first"); return; }
        history.commit(model);
        if (raise) model.raise(sel); else model.lower(sel);
        setStatus(raise ? "raised" : "lowered");
    }

    private void doUndo() {
        inspector.applyAll(); // merge pending edits without a history entry
        if (!history.canUndo()) { setStatus("nothing to undo"); return; }
        history.undo(model);
        canvas.select(null);
        if (nameField != null) nameField.setText(model.name);
        if (gridField != null) gridField.setText(String.valueOf((int) model.gridSize));
        refreshDesignSizeFields();
        setStatus("undo");
    }

    private void doRedo() {
        inspector.applyAll();
        if (!history.canRedo()) { setStatus("nothing to redo"); return; }
        history.redo(model);
        canvas.select(null);
        if (nameField != null) nameField.setText(model.name);
        if (gridField != null) gridField.setText(String.valueOf((int) model.gridSize));
        refreshDesignSizeFields();
        setStatus("redo");
    }

    private void onSelectionChanged() {
        inspector.rebind();
        WidgetModel sel = canvas.getSelected();
        if (sel != null) setStatus("selected " + sel.id);
        if (statusLabel != null) statusLabel.setText(statusText);
    }

    private void setStatus(String s) {
        statusText = s;
        if (statusLabel != null) statusLabel.setText(s);
    }

    private String warningText = "";

    /** Recompute the persistent validation warning (empty = no problems). */
    private void updateWarning() {
        java.util.List<String> dups = model.duplicateSlotIds();
        String text = dups.isEmpty() ? ""
                : "warning: duplicate slotId \"" + dups.get(0) + "\""
                + (dups.size() > 1 ? " (+" + (dups.size() - 1) + " more)" : "");
        if (text.equals(warningText)) return;
        warningText = text;
        if (warningLabel != null) warningLabel.setText(text);
    }

    // ------------------------------------------------------------ input

    @Override
    public void onTick(long tickDelta) {
        super.onTick(tickDelta);
        syncName();
        syncGrid();
        if (backdropField != null) model.backdrop = backdropField.getText().trim();
        syncDesignSize();
        updateWarning();
        long win = UIManager.get().getWindow();
        double[] mx = new double[1], my = new double[1];
        GLFW.glfwGetCursorPos(win, mx, my);
        boolean down = GLFW.glfwGetMouseButton(win, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
        boolean shift = GLFW.glfwGetKey(win, GLFW.GLFW_KEY_LEFT_SHIFT) == GLFW.GLFW_PRESS
                || GLFW.glfwGetKey(win, GLFW.GLFW_KEY_RIGHT_SHIFT) == GLFW.GLFW_PRESS;
        canvas.pollDrag((float) mx[0], (float) my[0], down, shift);
        tree.pollDrag((float) mx[0], (float) my[0], down);
    }

    /** Tree drag-and-drop reparent: move a widget into a container, after a
     *  sibling, or to the root. Undoable; canvas/positions are untouched. */
    private boolean doReparent(WidgetModel dragged, WidgetModel target, int mode) {
        if (dragged == null || dragged == target) return false;
        java.util.List<WidgetModel> from =
                dragged.parent != null ? dragged.parent.children : model.widgets;
        java.util.List<WidgetModel> to;
        switch (mode) {
            case TreeWidget.DROP_INTO:
                if (target == null || !target.isContainer()) return false;
                if (dragged.parent == target) return false; // already there
                to = target.children;
                break;
            case TreeWidget.DROP_AFTER:
                if (target == null) return false;
                to = target.parent != null ? target.parent.children : model.widgets;
                break;
            case TreeWidget.DROP_ROOT:
                if (dragged.parent == null) return false; // already root
                to = model.widgets;
                break;
            default:
                return false;
        }
        applyInspector();
        history.commit(model);
        from.remove(dragged);
        if (mode == TreeWidget.DROP_AFTER) {
            to.add(to.indexOf(target) + 1, dragged);
            dragged.parent = target.parent;
            setStatus("moved " + dragged.id + " after " + target.id);
        } else if (mode == TreeWidget.DROP_INTO) {
            to.add(dragged);
            dragged.parent = target;
            setStatus("moved " + dragged.id + " into " + target.id);
        } else {
            to.add(dragged);
            dragged.parent = null;
            setStatus("moved " + dragged.id + " to root");
        }
        canvas.select(dragged);
        return true;
    }

    @Override
    public void onMouseClick(int x, int y, int button) {
        applyInspector(); // commit pending edits before any action/selection
        // inspector fields live outside Screen's focus clearing; a click
        // anywhere else must drop their focus or they eat canvas keys
        // (Delete/arrows) as text edits
        if (!inspector.contains(x, y)) inspector.unfocus();
        super.onMouseClick(x, y, button);
    }

    @Override
    public void onKeyPress(int key) {
        // text input first: name field, then inspector fields
        if (nameField != null && nameField.keyPress(key)) return;
        if (backdropField != null && backdropField.keyPress(key)) return;
        if (gridField != null && gridField.keyPress(key)) return;
        if (designWField != null && designWField.keyPress(key)) return;
        if (designHField != null && designHField.keyPress(key)) return;
        if (inspector.keyPress(key)) return;

        long win = UIManager.get().getWindow();
        boolean ctrl = GLFW.glfwGetKey(win, GLFW.GLFW_KEY_LEFT_CONTROL) == GLFW.GLFW_PRESS
                || GLFW.glfwGetKey(win, GLFW.GLFW_KEY_RIGHT_CONTROL) == GLFW.GLFW_PRESS;
        boolean shift = GLFW.glfwGetKey(win, GLFW.GLFW_KEY_LEFT_SHIFT) == GLFW.GLFW_PRESS;

        if (ctrl) {
            switch (key) {
                case GLFW.GLFW_KEY_S: doSave(); return;
                case GLFW.GLFW_KEY_E: doExport(); return;
                case GLFW.GLFW_KEY_D: duplicateSelected(); return;
                case GLFW.GLFW_KEY_N: doNew(); return;
                case GLFW.GLFW_KEY_Z:
                    if (shift) doRedo(); else doUndo();
                    return;
                case GLFW.GLFW_KEY_Y: doRedo(); return;
                case GLFW.GLFW_KEY_UP: reorder(true); return;
                case GLFW.GLFW_KEY_DOWN: reorder(false); return;
                default: return;
            }
        }

        WidgetModel sel = canvas.getSelected();
        switch (key) {
            case GLFW.GLFW_KEY_DELETE:
                if (sel != null) {
                    applyInspector();
                    history.commit(model);
                    model.remove(sel);
                    canvas.select(null);
                    setStatus("deleted");
                }
                return;
            case GLFW.GLFW_KEY_LEFT:  nudge(sel, -1, 0, shift); return;
            case GLFW.GLFW_KEY_RIGHT: nudge(sel, 1, 0, shift); return;
            case GLFW.GLFW_KEY_UP:    nudge(sel, 0, -1, shift); return;
            case GLFW.GLFW_KEY_DOWN:  nudge(sel, 0, 1, shift); return;
            case GLFW.GLFW_KEY_ESCAPE:
                // walk up the hierarchy first (UMG-style parent grabbing), then deselect
                canvas.select(sel != null && sel.parent != null ? sel.parent : null);
                return;
            default:
        }
    }

    private void nudge(WidgetModel sel, int dx, int dy, boolean shift) {
        if (sel == null) return;
        applyInspector();
        // coalesce held-arrow repeats into one undo entry per burst/direction
        long now = System.currentTimeMillis();
        boolean coalesce = now - lastNudgeMs < 600 && dx == lastNudgeDX && dy == lastNudgeDY;
        if (!coalesce) history.commit(model);
        lastNudgeMs = now; lastNudgeDX = dx; lastNudgeDY = dy;
        int step = shift ? 10 : 1;
        sel.x += dx * step;
        sel.y += dy * step;
        inspector.rebind();
    }

    private long lastNudgeMs;
    private int lastNudgeDX = 2, lastNudgeDY = 2;

    private void duplicateSelected() {
        WidgetModel sel = canvas.getSelected();
        if (sel == null) return;
        applyInspector();
        history.commit(model);
        canvas.select(model.duplicate(sel));
        setStatus("duplicated -> " + canvas.getSelected().id);
    }

    @Override
    public void onCharTyped(int codepoint) {
        super.onCharTyped(codepoint); // Screen-level fields (name)
        inspector.charTyped(codepoint); // inspector's internal fields
    }
}
