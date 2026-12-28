package net.openvoxel.builder;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.widgets.TextField;
import net.openvoxel.engine.ui.widgets.Widget;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Property inspector card: sectioned rows (WIDGET / LAYOUT / SLOT /
 * PROPERTIES) bound to the selected WidgetModel, scrollable, with a
 * visible toggle and a 3x3 anchor picker. Edits apply on Enter, on
 * selection change, and before Save/Export (DesignerScreen calls applyAll()).
 */
public class InspectorWidget extends Widget {

    private static final float LABEL_W = 132f;
    private static final float ROW_H = 26f;
    private static final float SECTION_H = 24f;
    private static final float FIELD_H = 22f;
    private static final float PICKER_CELL = 22f;
    private static final float PICKER_GAP = 2f;
    /** Extra space below the anchor row for the 3x3 picker (70 tall + margin). */
    private static final float PICKER_EXTRA = 50f;
    private static final String[] ANCHORS = {"tl","tc","tr","cl","c","cr","bl","bc","br"};

    private static final int E_SECTION = 0, E_FIELD = 1, E_TOGGLE = 2;

    private static final class Entry {
        final int kind;
        final String text;      // section title (E_SECTION)
        final int fieldIndex;   // index into fields/keys (E_FIELD)
        float cy, ch;           // content-relative y and height (layout())
        Entry(int kind, String text, int fieldIndex) {
            this.kind = kind; this.text = text; this.fieldIndex = fieldIndex;
        }
    }

    private boolean anchorPicker;
    private final Supplier<WidgetModel> selection;
    private final Consumer<String> statusSink;
    /** Rewrites an image src before it is applied (imports absolute-path
     *  files into the project's assets/). Null = no import hook. */
    private java.util.function.UnaryOperator<String> srcImporter;

    private WidgetModel bound;
    private final List<TextField> fields = new ArrayList<>();
    private final List<String> keys = new ArrayList<>(); // row property keys, parallel to fields
    private final List<Entry> entries = new ArrayList<>();
    private float contentHeight;
    private float scroll;
    private float mouseX, mouseY;
    private TextField lastFocused;

    public InspectorWidget(float x, float y, float w, float h,
                           Supplier<WidgetModel> selection, Consumer<String> statusSink) {
        super(x, y, w, h);
        this.selection = selection;
        this.statusSink = statusSink;
    }

    /** Enables absolute-path image import: pasted filesystem paths are
     *  copied into the project's assets/ and the src is rewritten. */
    public void setSrcImporter(java.util.function.UnaryOperator<String> importer) {
        this.srcImporter = importer;
    }

    // ------------------------------------------------------------ layout

    private float contentTop() { return y + BuilderUi.HEADER_H + 1; }
    private float viewH() { return height - BuilderUi.HEADER_H - 1; }
    private float maxScroll() { return Math.max(0f, contentHeight - viewH()); }

    /** Rebind rows to a (possibly null) model. Called on selection change. */
    public void rebind() {
        WidgetModel m = selection.get();
        if (m == bound) { refreshValues(); return; }
        bound = m;
        fields.clear();
        keys.clear();
        entries.clear();
        scroll = 0;
        lastFocused = null;
        anchorPicker = m != null && m.parent == null;
        if (m == null) { layout(); return; }

        section("WIDGET");
        addRow("id");
        entries.add(new Entry(E_TOGGLE, null, -1));

        if (m.parent == null) {
            section("LAYOUT");
            addRow("x");
            addRow("y");
            addRow("w");
            addRow("h");
            addRow("anchor");
        } else if (m.parent.isCanvasContainer()) {
            // canvas child: owns its position relative to the panel
            section("LAYOUT");
            addRow("x");
            addRow("y");
            addRow("w");
            addRow("h");
        } else {
            section("LAYOUT");
            addRow("w");
            addRow("h");
            if (!m.parent.type.equals("scrollbox")) {
                // box slot child (scrollbox children have no slot data)
                section("SLOT");
                addRow("weight");
                addRow("pad");
                addRow("hAlign");
                addRow("vAlign");
            }
        }

        // defaults first (covers props added after the project was saved),
        // then any extra saved keys
        java.util.LinkedHashSet<String> propKeys =
                new java.util.LinkedHashSet<>(WidgetModel.defaultProps(m.type).keySet());
        propKeys.addAll(m.props.keySet());
        if (!propKeys.isEmpty()) {
            section("PROPERTIES");
            for (String k : propKeys) addRow(k);
        }
        layout();
    }

    private void section(String title) {
        entries.add(new Entry(E_SECTION, title, -1));
    }

    private void addRow(String key) {
        int i = fields.size();
        TextField f = new TextField(0, 0, 100, FIELD_H, "");
        f.setText(valueFor(key));
        fields.add(f);
        keys.add(key);
        entries.add(new Entry(E_FIELD, null, i));
    }

    /** Assign content-relative y/height to every entry. */
    private void layout() {
        float cy = 0f;
        for (Entry e : entries) {
            e.cy = cy;
            if (e.kind == E_SECTION) {
                e.ch = SECTION_H;
            } else if (e.kind == E_TOGGLE) {
                e.ch = ROW_H;
            } else {
                e.ch = ROW_H;
                if (anchorPicker && "anchor".equals(keys.get(e.fieldIndex))) {
                    e.ch += PICKER_EXTRA;
                }
            }
            cy += e.ch;
        }
        contentHeight = cy + 8f;
    }

    /** Same model, new values (drag/nudge): update unfocused fields only. */
    private void refreshValues() {
        if (bound == null) return;
        for (int i = 0; i < fields.size(); i++) {
            TextField f = fields.get(i);
            if (f == lastFocused) continue; // never clobber an in-progress edit
            f.setText(valueFor(keys.get(i)));
        }
    }

    private String valueFor(String key) {
        switch (key) {
            case "id": return bound.id;
            case "x": return num(bound.x);
            case "y": return num(bound.y);
            case "w": return num(bound.width);
            case "h": return num(bound.height);
            case "anchor": return bound.anchor;
            case "weight": return num(bound.slotWeight);
            case "pad": return num(bound.slotPad);
            case "hAlign": return bound.slotHAlign;
            case "vAlign": return bound.slotVAlign;
            case "visible": return String.valueOf(bound.visible);
            default:
                // missing key (older project): show the type's default value
                if (!bound.props.containsKey(key)) {
                    return WidgetModel.defaultProps(bound.type).getOrDefault(key, "");
                }
                return bound.prop(key);
        }
    }

    private static String num(float v) {
        return v == (int) v ? String.valueOf((int) v) : String.format(java.util.Locale.ROOT, "%.2f", v);
    }

    // ------------------------------------------------------------ apply

    /** Push all field values into the bound model. Safe to call any time. */
    public void applyAll() {
        if (bound == null) return;
        float oldX = bound.x, oldY = bound.y, oldW = bound.width, oldH = bound.height;
        String gridLayoutBefore = bound.type.equals("invgrid") ? gridLayoutKey(bound) : null;
        for (int i = 0; i < fields.size(); i++) {
            String key = keys.get(i);
            String value = fields.get(i).getText().trim();
            switch (key) {
                case "id":
                    if (!value.isEmpty()) bound.id = value;
                    break;
                case "x": bound.x = parse(value, bound.x); break;
                case "y": bound.y = parse(value, bound.y); break;
                case "w": bound.width = Math.max(4, parse(value, bound.width)); break;
                case "h": bound.height = Math.max(4, parse(value, bound.height)); break;
                case "anchor":
                    if (value.matches("tl|tc|tr|cl|c|cr|bl|bc|br")) bound.anchor = value;
                    else statusSink.accept("anchor must be tl/tc/tr/cl/c/cr/bl/bc/br");
                    break;
                case "weight":
                    bound.slotWeight = Math.max(0, parse(value, bound.slotWeight));
                    break;
                case "pad":
                    bound.slotPad = Math.max(0, parse(value, bound.slotPad));
                    break;
                case "hAlign":
                    if (isAlign(value)) bound.slotHAlign = value;
                    else statusSink.accept("hAlign must be fill/start/center/end");
                    break;
                case "vAlign":
                    if (isAlign(value)) bound.slotVAlign = value;
                    else statusSink.accept("vAlign must be fill/start/center/end");
                    break;
                case "visible":
                    bound.visible = value.equalsIgnoreCase("true") || value.equals("1");
                    break;
                default:
                    if (key.equals("src") && bound.type.equals("image") && !value.equals(bound.prop("src"))) {
                        // Absolute filesystem path: import into the project
                        // assets/ and rewrite the src to the relative copy.
                        java.util.function.UnaryOperator<String> importer = srcImporter;
                        if (importer != null) {
                            try {
                                String imported = importer.apply(value);
                                if (imported != null) {
                                    value = imported;
                                    statusSink.accept("imported image into project: " + imported);
                                }
                            } catch (Exception e) {
                                statusSink.accept("image import failed: " + e.getMessage());
                                return;
                            }
                        }
                        // new source: snap the rect to the image's native size
                        try {
                            net.openvoxel.engine.rendering.Texture probe =
                                    new net.openvoxel.engine.rendering.Texture(value);
                            bound.width = probe.getWidth();
                            bound.height = probe.getHeight();
                            probe.cleanup();
                            statusSink.accept("image size: " + probe.getWidth() + "x" + probe.getHeight());
                        } catch (RuntimeException e) {
                            statusSink.accept("image not found: " + value);
                        }
                    }
                    bound.props.put(key, value);
            }
        }
        // an inventory grid's box is derived from its layout props, not stretched
        if (gridLayoutBefore != null && !gridLayoutBefore.equals(gridLayoutKey(bound))) {
            bound.fitInventoryGrid();
        }
        // panels scale their canvas children when resized through the inspector
        if (bound.isCanvasContainer() && oldW > 0 && oldH > 0
                && (bound.width != oldW || bound.height != oldH || bound.x != oldX || bound.y != oldY)) {
            WidgetModel.scaleCanvasTree(bound, oldX, oldY, bound.x, bound.y,
                    bound.width / oldW, bound.height / oldH);
        }
    }

    /** Drop text focus from every row field (canvas clicks steal it back). */
    public void unfocus() {
        for (TextField f : fields) f.setFocused(false);
        lastFocused = null;
    }

    private float parse(String s, float fallback) {
        try { return Float.parseFloat(s); }
        catch (NumberFormatException e) {
            statusSink.accept("not a number: '" + s + "' (kept old value)");
            return fallback;
        }
    }

    private static boolean isAlign(String v) {
        return v.equals("fill") || v.equals("start") || v.equals("center") || v.equals("end");
    }

    /** The invgrid props whose change re-fits the model box to the slot strip. */
    private static String gridLayoutKey(WidgetModel m) {
        return m.prop("count") + "|" + m.prop("direction") + "|"
                + m.prop("slotSize") + "|" + m.prop("spacing");
    }

    // ------------------------------------------------------------ input

    /** Enter applies; everything else routes to the focused field. */
    public boolean keyPress(int key) {
        TextField focused = lastFocused;
        if (focused == null) return false;
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            applyAll();
            focused.setFocused(false);
            lastFocused = null;
            statusSink.accept("applied");
            return true;
        }
        return focused.keyPress(key);
    }

    public void charTyped(int codepoint) {
        for (TextField f : fields) f.charTyped(codepoint);
    }

    public boolean hasFocus() {
        return lastFocused != null;
    }

    @Override
    public void update(float mx, float my) {
        super.update(mx, my);
        mouseX = mx;
        mouseY = my;
    }

    @Override
    public boolean onScroll(float mx, float my, double dy) {
        if (!hovered) return false;
        scroll = Math.max(0f, Math.min(maxScroll(), scroll - (float) dy * 30f));
        return true;
    }

    private float pickerX() { return x + LABEL_W + 100f; }

    @Override
    public boolean onClick(float mouseX, float mouseY, int button) {
        applyAll(); // commit the field being left before switching focus
        for (TextField f : fields) f.setFocused(false);
        lastFocused = null;
        if (bound == null) return true;
        float ct = contentTop();
        if (mouseY < ct || mouseY > ct + viewH()) return true;
        for (Entry e : entries) {
            float ry = ct + e.cy - scroll;
            if (mouseY < ry || mouseY >= ry + e.ch) continue;
            if (e.kind == E_TOGGLE) {
                bound.visible = !bound.visible;
                statusSink.accept(bound.id + (bound.visible ? " shown" : " hidden"));
                return true;
            }
            if (e.kind != E_FIELD) return true;
            String key = keys.get(e.fieldIndex);
            if (anchorPicker && key.equals("anchor")) {
                float px = pickerX(), py = ry + ROW_H + 2f;
                for (int c = 0; c < 9; c++) {
                    float cx = px + (c % 3) * (PICKER_CELL + PICKER_GAP);
                    float cy = py + (c / 3) * (PICKER_CELL + PICKER_GAP);
                    if (mouseX >= cx && mouseX <= cx + PICKER_CELL
                            && mouseY >= cy && mouseY <= cy + PICKER_CELL) {
                        bound.anchor = ANCHORS[c];
                        fields.get(e.fieldIndex).setText(ANCHORS[c]);
                        statusSink.accept("anchor " + ANCHORS[c]);
                        return true;
                    }
                }
            }
            TextField f = fields.get(e.fieldIndex);
            if (f.contains(mouseX, mouseY)) {
                f.setFocused(true);
                lastFocused = f;
            }
            return true;
        }
        return true; // clicks inside the inspector are always its own
    }

    // ------------------------------------------------------------ render

    @Override
    protected void renderWidget() {
        rebind(); // picks up external selection changes (delete, load, etc.)
        BuilderUi.card(x, y, width, height);
        BuilderUi.cardHeader(x, y, width, "INSPECTOR");
        if (bound != null) {
            BuilderUi.textRight(bound.type, x + width - 10, y + 1, BuilderUi.HEADER_H - 1,
                    0.85f, BuilderUi.ACCENT);
        }
        float ct = contentTop();
        float vh = viewH();

        if (bound == null) {
            String l1 = "No selection";
            String l2 = "Click a widget on the canvas";
            String l3 = "or pick one in the hierarchy";
            float cy = ct + vh * 0.36f;
            BuilderUi.text(l1, x + (width - BuilderUi.textW(l1, 1f)) / 2f, cy, 22f, 1f, BuilderUi.DIM);
            BuilderUi.text(l2, x + (width - BuilderUi.textW(l2, 0.85f)) / 2f, cy + 22f, 20f, 0.85f,
                    new float[]{BuilderUi.DIM[0], BuilderUi.DIM[1], BuilderUi.DIM[2], 0.7f});
            BuilderUi.text(l3, x + (width - BuilderUi.textW(l3, 0.85f)) / 2f, cy + 42f, 20f, 0.85f,
                    new float[]{BuilderUi.DIM[0], BuilderUi.DIM[1], BuilderUi.DIM[2], 0.7f});
            return;
        }

        scroll = Math.max(0f, Math.min(maxScroll(), scroll));
        BuilderUi.Clip clip = BuilderUi.clip(x + 1, ct, width - 2, vh);

        // hovered entry (for row highlight)
        int hoverEntry = -1;
        if (mouseY >= ct && mouseY <= ct + vh) {
            for (int i = 0; i < entries.size(); i++) {
                Entry e = entries.get(i);
                float ry = ct + e.cy - scroll;
                if (mouseY >= ry && mouseY < ry + e.ch) { hoverEntry = i; break; }
            }
        }

        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            float ry = ct + e.cy - scroll;
            if (ry + e.ch < ct || ry > ct + vh) continue;
            switch (e.kind) {
                case E_SECTION:
                    if (i > 0) BuilderUi.dividerH(x + 8, ry, width - 16);
                    BuilderUi.text(e.text, x + 12, ry, SECTION_H, 0.8f,
                            new float[]{BuilderUi.DIM[0], BuilderUi.DIM[1], BuilderUi.DIM[2], 0.8f});
                    break;
                case E_TOGGLE: {
                    if (i == hoverEntry) {
                        GLUIRenderer.drawPanel(x + 1, ry, width - 2, ROW_H,
                                BuilderUi.HOVER[0], BuilderUi.HOVER[1], BuilderUi.HOVER[2], BuilderUi.HOVER[3]);
                    }
                    BuilderUi.text("visible", x + 12, ry, ROW_H, 0.95f, BuilderUi.DIM);
                    float pw = 40f, ph = 18f;
                    float px = x + LABEL_W, py = ry + (ROW_H - ph) / 2f;
                    float[] fill = bound.visible ? BuilderUi.OK_DEEP : BuilderUi.SUNKEN;
                    GLUIRenderer.drawPanel(px, py, pw, ph, fill[0], fill[1], fill[2], fill[3]);
                    GLUIRenderer.drawBorder(px, py, pw, ph, 1f,
                            BuilderUi.BORDER[0], BuilderUi.BORDER[1], BuilderUi.BORDER[2], BuilderUi.BORDER[3]);
                    float kx = bound.visible ? px + pw - 16f : px + 2f;
                    float[] kc = bound.visible ? BuilderUi.OK : BuilderUi.DIM;
                    GLUIRenderer.drawPanel(kx, py + 2f, 14f, ph - 4f, kc[0], kc[1], kc[2], 1f);
                    BuilderUi.text(bound.visible ? "on" : "off", px + pw + 10f, ry, ROW_H, 0.85f,
                            bound.visible ? BuilderUi.OK : BuilderUi.DIM);
                    break;
                }
                default: {
                    String key = keys.get(e.fieldIndex);
                    if (i == hoverEntry) {
                        GLUIRenderer.drawPanel(x + 1, ry, width - 2, ROW_H,
                                BuilderUi.HOVER[0], BuilderUi.HOVER[1], BuilderUi.HOVER[2], 0.6f);
                    }
                    BuilderUi.text(key, x + 12, ry, ROW_H, 0.95f, BuilderUi.DIM);
                    TextField f = fields.get(e.fieldIndex);
                    float fw = width - LABEL_W - 14f;
                    boolean isAnchor = anchorPicker && key.equals("anchor");
                    if (isAnchor) fw = 92f;
                    f.setBounds(x + LABEL_W, ry + (ROW_H - FIELD_H) / 2f, fw, FIELD_H);
                    f.render();
                    if (isAnchor) drawAnchorPicker(ry);
                    break;
                }
            }
        }
        BuilderUi.unclip(clip);

        BuilderUi.scrollbar(x + width - 7, ct, vh, contentHeight, scroll, vh);
    }

    /** UMG-style 3x3 anchor picker beside the anchor field (root widgets). */
    private void drawAnchorPicker(float rowY) {
        float px = pickerX(), py = rowY + ROW_H + 2f;
        for (int i = 0; i < 9; i++) {
            float cx = px + (i % 3) * (PICKER_CELL + PICKER_GAP);
            float cy = py + (i / 3) * (PICKER_CELL + PICKER_GAP);
            boolean active = ANCHORS[i].equals(bound.anchor);
            if (active) {
                GLUIRenderer.drawPanel(cx, cy, PICKER_CELL, PICKER_CELL,
                        BuilderUi.ACCENT[0], BuilderUi.ACCENT[1], BuilderUi.ACCENT[2], 1f);
                GLUIRenderer.drawPanel(cx + 7, cy + 7, 8, 8, BuilderUi.TEXT[0], BuilderUi.TEXT[1], BuilderUi.TEXT[2], 1f);
            } else {
                GLUIRenderer.drawPanel(cx, cy, PICKER_CELL, PICKER_CELL,
                        BuilderUi.SUNKEN[0], BuilderUi.SUNKEN[1], BuilderUi.SUNKEN[2], BuilderUi.SUNKEN[3]);
                GLUIRenderer.drawBorder(cx, cy, PICKER_CELL, PICKER_CELL, 1f,
                        BuilderUi.BORDER[0], BuilderUi.BORDER[1], BuilderUi.BORDER[2], BuilderUi.BORDER[3]);
                GLUIRenderer.drawPanel(cx + 8, cy + 8, 6, 6,
                        BuilderUi.DIM[0], BuilderUi.DIM[1], BuilderUi.DIM[2], 0.6f);
            }
        }
    }
}
