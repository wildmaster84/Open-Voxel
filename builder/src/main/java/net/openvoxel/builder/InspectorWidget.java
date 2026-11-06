package net.openvoxel.builder;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.widgets.TextField;
import net.openvoxel.engine.ui.widgets.Widget;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Property inspector: one widget that internally manages a column of
 * Label + TextField rows bound to the selected WidgetModel. Edits apply on
 * Enter, on selection change, and before Save/Export (DesignerScreen calls
 * applyAll()).
 */
public class InspectorWidget extends Widget {

    private static final float ROW_H = 28f;
    private static final float LABEL_W = 86f;
    private static final String[] ANCHORS = {"tl","tc","tr","cl","c","cr","bl","bc","br"};
    /** Extra vertical space reserved below the anchor row for the 3x3 picker. */
    private static final float PICKER_EXTRA = 56f;
    private boolean anchorPicker;

    private final Supplier<WidgetModel> selection;
    private final Consumer<String> statusSink;
    /** Rewrites an image src before it is applied (imports absolute-path
     *  files into the project's assets/). Null = no import hook. */
    private java.util.function.UnaryOperator<String> srcImporter;

    private WidgetModel bound;
    private final List<TextField> fields = new ArrayList<>();
    private final List<String> keys = new ArrayList<>(); // row property keys, parallel to fields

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

    /** Rebind rows to a (possibly null) model. Called on selection change. */
    public void rebind() {
        WidgetModel m = selection.get();
        if (m == bound) { refreshValues(); return; }
        bound = m;
        fields.clear();
        keys.clear();
        anchorPicker = m != null && m.parent == null;
        if (m == null) return;
        addRow("id");
        if (m.parent == null) {
            addRow("x");
            addRow("y");
            addRow("anchor");
        } else if (m.parent.isCanvasContainer()) {
            // canvas child: owns its position relative to the panel
            addRow("x");
            addRow("y");
        } else if (!m.parent.type.equals("scrollbox")) {
            // box slot child (scrollbox children have no slot data)
            addRow("weight");
            addRow("pad");
            addRow("hAlign");
            addRow("vAlign");
        }
        addRow("w");
        addRow("h");
        addRow("visible");
        // defaults first (covers props added after the project was saved),
        // then any extra saved keys
        java.util.LinkedHashSet<String> propKeys =
                new java.util.LinkedHashSet<>(WidgetModel.defaultProps(m.type).keySet());
        propKeys.addAll(m.props.keySet());
        for (String k : propKeys) addRow(k);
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

    private void addRow(String key) {
        int i = fields.size();
        float ry = rowY(i);
        TextField f = new TextField(x + LABEL_W, ry, width - LABEL_W - 8, 22, "");
        f.setText(valueFor(key));
        // anchor row on root widgets: narrow the field to make room for the 3x3 picker
        if (key.equals("anchor") && anchorPicker) f.setBounds(f.getX(), f.getY(), 96, 22);
        fields.add(f);
        keys.add(key);
    }

    /** Row y; rows below the anchor row shift down when the picker is shown. */
    private float rowY(int i) {
        float ry = y + 34 + i * ROW_H;
        if (anchorPicker) {
            int ai = keys.indexOf("anchor");
            if (ai >= 0 && i > ai) ry += PICKER_EXTRA;
        }
        return ry;
    }

    private float pickerX() { return x + LABEL_W + 104; }
    private float pickerY() { return y + 34 + keys.indexOf("anchor") * ROW_H; }

    private static String num(float v) {
        return v == (int) v ? String.valueOf((int) v) : String.format(java.util.Locale.ROOT, "%.2f", v);
    }

    /** Push all field values into the bound model. Safe to call any time. */
    public void applyAll() {
        if (bound == null) return;
        float oldX = bound.x, oldY = bound.y, oldW = bound.width, oldH = bound.height;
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

    /** Enter applies; everything else routes to the focused field. */
    public boolean keyPress(int key) {
        TextField focused = focusedField();
        if (focused == null) return false;
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            applyAll();
            focused.setFocused(false);
            statusSink.accept("applied");
            return true;
        }
        return focused.keyPress(key);
    }

    public void charTyped(int codepoint) {
        for (TextField f : fields) f.charTyped(codepoint);
    }

    public boolean hasFocus() {
        return focusedField() != null;
    }

    private TextField focusedField() {
        // TextField.focused is private; track via click routing instead.
        return lastFocused;
    }

    private TextField lastFocused;

    @Override
    public boolean onClick(float mouseX, float mouseY, int button) {
        applyAll(); // commit the field being left before switching focus
        lastFocused = null;
        if (anchorPicker && bound != null) {
            int ai = keys.indexOf("anchor");
            if (ai >= 0) {
                float px = pickerX(), py = pickerY();
                for (int i = 0; i < 9; i++) {
                    float cx = px + (i % 3) * 26f, cy = py + (i / 3) * 26f;
                    // 3 rows are taller than the field row: only take clicks while visible
                    if (mouseX >= cx && mouseX <= cx + 24 && mouseY >= cy && mouseY <= cy + 24
                            && cy + 24 <= y + height) {
                        bound.anchor = ANCHORS[i];
                        fields.get(ai).setText(ANCHORS[i]);
                        statusSink.accept("anchor " + ANCHORS[i]);
                        return true;
                    }
                }
            }
        }
        for (TextField f : fields) {
            boolean hit = f.contains(mouseX, mouseY);
            f.setFocused(hit);
            if (hit) lastFocused = f;
        }
        return true; // clicks inside the inspector are always its own
    }

    @Override
    protected void renderWidget() {
        rebind(); // picks up external selection changes (delete, load, etc.)
        float[] bc = Theme.BORDER;
        GLUIRenderer.drawBorder(x, y, width, height, 1f, bc[0], bc[1], bc[2], bc[3]);

        float[] tt = Theme.TEXT;
        float[] td = Theme.TEXT_DIM;
        if (bound == null) {
            GLUIRenderer.drawText("INSPECTOR", x + 8, y + 22, tt[0], tt[1], tt[2], tt[3]);
            GLUIRenderer.drawText("No selection", x + 8, y + 34 + ROW_H, td[0], td[1], td[2], td[3]);
            GLUIRenderer.drawText("Click a widget on the canvas.", x + 8, y + 34 + ROW_H * 2,
                    td[0], td[1], td[2], td[3]);
            return;
        }

        GLUIRenderer.drawText("INSPECTOR: " + bound.type, x + 8, y + 22, tt[0], tt[1], tt[2], tt[3]);
        for (int i = 0; i < fields.size(); i++) {
            float ry = rowY(i);
            if (ry + ROW_H > y + height) break; // clip at panel bottom
            GLUIRenderer.drawText(keys.get(i), x + 8, ry + 16, td[0], td[1], td[2], td[3]);
            fields.get(i).render();
        }
        // UMG-style 3x3 anchor picker beside the anchor field (root widgets)
        if (anchorPicker && keys.indexOf("anchor") >= 0) {
            float px = pickerX(), py = pickerY();
            for (int i = 0; i < 9; i++) {
                float cx = px + (i % 3) * 26f, cy = py + (i / 3) * 26f;
                if (cy + 24 > y + height) break; // clip at panel bottom
                boolean active = ANCHORS[i].equals(bound.anchor);
                if (active) {
                    GLUIRenderer.drawPanel(cx, cy, 24, 24, 0.25f, 0.5f, 0.9f, 1f);
                } else {
                    GLUIRenderer.drawPanel(cx, cy, 24, 24,
                            Theme.SUNKEN[0], Theme.SUNKEN[1], Theme.SUNKEN[2], Theme.SUNKEN[3]);
                    float[] bc2 = Theme.BORDER;
                    GLUIRenderer.drawBorder(cx, cy, 24, 24, 1f, bc2[0], bc2[1], bc2[2], bc2[3]);
                }
            }
        }
    }
}
