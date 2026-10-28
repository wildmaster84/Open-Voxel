package net.openvoxel.builder;

import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.UIManager;
import net.openvoxel.engine.ui.widgets.Button;
import net.openvoxel.engine.ui.widgets.Label;
import net.openvoxel.engine.ui.widgets.Screen;
import net.openvoxel.engine.ui.widgets.TextField;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Path;

/**
 * The builder's root screen: toolbar (top), palette + hierarchy (left),
 * design canvas (center), arrange tools + inspector (right), status bar
 * (bottom). Canvas and inspector are persistent instances so
 * selection/scroll survive window resizes.
 */
public class DesignerScreen extends Screen {

    private final ScreenModel model = new ScreenModel();
    private final CanvasWidget canvas;
    private final InspectorWidget inspector;
    private final TreeWidget tree;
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
        buildToolbar(w);
        buildLeftColumn(w, h);
        buildRightColumn(w, h);

        // canvas (persistent instance, re-bounded)
        canvas.setBounds(LEFT_W + 20, 48, w - LEFT_W - RIGHT_W - 48, h - 48 - STATUS_H - 8);
        add(canvas);

        buildStatusBar(w, h);
    }

    private static final float LEFT_W = 150;
    private static final float RIGHT_W = 280;
    private static final float STATUS_H = 24;

    // ------------------------------------------------------------ layout

    private void buildToolbar(float w) {
        float tx = 8;
        tx = tool(tx, "New", b -> doNew());
        tx = tool(tx, "Open", b -> doOpen());
        tx = tool(tx, "Import", b -> doImport());
        tx = tool(tx, "Save", b -> doSave());
        tx = tool(tx, "Export Java", b -> doExport());
        tx = tool(tx, "Export Plugin", b -> doExportPlugin()) + 8;

        nameField = add(new TextField(tx, 8, 160, 28, "screen name"));
        nameField.setText(model.name);

        // design size docked to the right edge
        designHField = add(new TextField(w - 68, 8, 56, 28, "design h"));
        designHField.setText(String.valueOf((int) model.designH));
        add(new Label(w - 80, 24, "x"));
        designWField = add(new TextField(w - 140, 8, 56, 28, "design w"));
        designWField.setText(String.valueOf((int) model.designW));
        add(new Label(w - 196, 24, "design"))
                .color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]);
    }

    private void buildLeftColumn(float w, float h) {
        add(new Label(14, 64, "PALETTE"));
        String[][][] paletteSections = {
                {{"button", "Button"}, {"label", "Label"}, {"image", "Image"},
                 {"textfield", "Text Field"}, {"checkbox", "Checkbox"}, {"slider", "Slider"}},
                {{"panel", "Panel"}, {"window", "Window"}, {"vbox", "VBox"}, {"hbox", "HBox"},
                 {"scrollbox", "Scroll Box"}, {"spacer", "Spacer"}},
                {{"itemslot", "Item Slot"}, {"pingbars", "Ping Bars"}, {"playerpreview", "Player Preview"}}};
        String[] sectionNames = {"BASIC", "CONTAINERS", "GAME"};
        float py = 82;
        for (int sec = 0; sec < paletteSections.length; sec++) {
            add(new Label(14, py, sectionNames[sec]))
                    .color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]);
            py += 16;
            String[][] section = paletteSections[sec];
            for (int i = 0; i < section.length; i++) {
                String type = section[i][0];
                add(new Button(12, py + i * 26, LEFT_W - 20, 24, section[i][1], b -> addWidget(type)));
            }
            py += section.length * 26 + 12;
        }

        float treeY = py + 4;
        add(new Label(14, treeY, "HIERARCHY"));
        tree.setBounds(12, treeY + 14, LEFT_W - 12, h - STATUS_H - 10 - (treeY + 14));
        add(tree);
    }

    private void buildRightColumn(float w, float h) {
        float rx = w - RIGHT_W - 8;

        add(new Label(rx + 6, 64, "ARRANGE"));
        add(new Label(rx + 6, 86, "grid"))
                .color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]);
        gridField = add(new TextField(rx + 40, 70, 44, 24, ""));
        gridField.setText(String.valueOf((int) model.gridSize));

        String[][] alignH = {{"L", "l"}, {"C", "hc"}, {"R", "r"}};
        for (int i = 0; i < alignH.length; i++) {
            String a = alignH[i][1];
            add(new Button(rx + 92 + i * 44, 70, 40, 24, alignH[i][0], b -> alignSelected(a)));
        }
        String[][] alignV = {{"T", "t"}, {"M", "vc"}, {"B", "b"}};
        for (int i = 0; i < alignV.length; i++) {
            String a = alignV[i][1];
            add(new Button(rx + 140 + i * 44, 98, 40, 24, alignV[i][0], b -> alignSelected(a)));
        }
        add(new Button(rx + 6, 98, 60, 24, "Raise", b -> reorder(true)));
        add(new Button(rx + 72, 98, 60, 24, "Lower", b -> reorder(false)));

        add(new Label(rx + 6, 146, "CANVAS"));
        backdropField = add(new TextField(rx + 6, 156, RIGHT_W - 14, 24, "backdrop image (in-game shot)"));
        backdropField.maxLength(256);
        backdropField.setText(model.backdrop);

        inspector.setBounds(rx, 194, RIGHT_W, h - STATUS_H - 10 - 194);
        add(inspector);
    }

    private void buildStatusBar(float w, float h) {
        float sy = h - STATUS_H + 8;
        statusLabel = add(new Label(12, sy, statusText));
        statusLabel.color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]);
        // persistent model-validation warning (duplicate itemslot slotIds);
        // kept current by onTick, unlike the transient status line
        warningLabel = add(new Label(420, sy, warningText));
        warningLabel.color(Theme.RED[0], Theme.RED[1], Theme.RED[2], Theme.RED[3]);

        String hints = "ctrl+Z/Y undo/redo   ctrl+D dup   del remove   ctrl+up/dn z-order   "
                + "arrows nudge (+shift x10)   + adds into selected box";
        float hw = net.openvoxel.engine.ui.GLUIRenderer.getTextWidth(hints);
        add(new Label(w - hw - 12, sy, hints))
                .color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]);
    }

    private float tool(float x, String label, java.util.function.Consumer<Button> action) {
        float bw = net.openvoxel.engine.ui.GLUIRenderer.getTextWidth(label) + 28;
        add(new Button(x, 8, bw, 28, label, action));
        return x + bw + 8;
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
            setStatus("imported " + model.name + " — project saved"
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
