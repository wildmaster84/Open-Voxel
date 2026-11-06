package net.openvoxel.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

import org.lwjgl.glfw.GLFW;

import net.openvoxel.client.net.NetClient;
import net.openvoxel.engine.gui.GUI;
import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.UIManager;
import net.openvoxel.engine.ui.widgets.Button;
import net.openvoxel.engine.ui.widgets.Label;
import net.openvoxel.engine.ui.widgets.Panel;
import net.openvoxel.engine.ui.widgets.TextField;
import net.openvoxel.engine.ui.widgets.Widget;

/**
 * A UI described by the game server and rendered locally (protocol v9).
 * The server sends a bounded, declarative element list -- labels,
 * buttons, text fields, toggles, choices, progress bars, images, solid
 * rects, window frames -- and this screen renders it with the engine's
 * own widgets. The server never sends layout/rendering logic, only
 * data; every value is length-capped and unknown element types are
 * dropped on parse.
 *
 * <p>Elements default to automatic vertical flow; an element with a
 * position (see Ui.Builder.at) is placed absolutely, in percent of its
 * containing area. Elements with a windowId lay out inside that
 * window's content area and move with it.
 *
 * <p><b>Windows.</b> A type-11 element declares a draggable,
 * overlapping window. Window chrome -- title bar, [x] button, z-order,
 * dragging -- is entirely client-side presentation: the server's model
 * stays declarative and event-driven. The [x] button hides the window
 * locally and fires a "close" event (elementId = windowId, value
 * "window") so the plugin can drop it from its model; reopening the UI
 * with the window declared again brings it back. Window positions are
 * cached per connection, so an app reopens where the user left it.
 *
 * <p>Interactions flow back as UI_EVENT packets: "click" for buttons,
 * clickable images and rects, "toggle"/"change" when those controls
 * flip, and a full state flush (every text field's "text" plus
 * toggle/choice state) before each click and close, so the server
 * always sees complete form state. Elements with an id can be updated
 * in place via UI_UPDATE; their state lives in the dyn* maps so a
 * rebuild (resize, drag) never loses it. One server UI at a time: a new
 * UI_OPEN replaces the current screen silently.
 */
public final class ServerUiScreen extends GUI {

    /** One parsed element. Text fields are already length-capped. */
    public static final class Element {
        public final int type;       // TYPE_* wire value (protocol v9)
        public final String id;
        public final String text;    // label/button/toggle/choice/progress text,
                                     // text-field placeholder, or window title
        public final String value;   // initial value (text, "true"/"false",
                                     // selected option, fraction, #RRGGBB[AA])
        public final String extra;   // choice options joined \n, or image assetId
        public final int x, y, w, h; // % of containing area; all-zero = auto flow
        public final String windowId;// window group; "" = root panel layer
        public final int color;      // text color 0xRRGGBB; -1 = theme default (v15)
        public Element(int type, String id, String text, String value, String extra,
                       int x, int y, int w, int h, String windowId) {
            this(type, id, text, value, extra, x, y, w, h, windowId, -1);
        }
        public Element(int type, String id, String text, String value, String extra,
                       int x, int y, int w, int h, String windowId, int color) {
            this.type = type; this.id = id; this.text = text;
            this.value = value; this.extra = extra;
            this.x = x; this.y = y; this.w = w; this.h = h;
            this.windowId = windowId;
            this.color = color;
        }
    }

    // Element types (wire values, protocol v9). Also used by NetClient's
    // parse loop to drop unknown types.
    public static final int TYPE_LABEL = 1, TYPE_BUTTON = 2, TYPE_TEXT_FIELD = 3,
            TYPE_TOGGLE = 4, TYPE_CHOICE = 5, TYPE_PROGRESS = 6, TYPE_SPACER = 7,
            TYPE_SEPARATOR = 8, TYPE_IMAGE = 9, TYPE_RECT = 10, TYPE_WINDOW = 11;

    private static ServerUiScreen current; // one at a time (main thread only)

    /** Window rects ({x,y,w,h} in % of panel) persist across UI replaces
     *  within a connection, so an app reopens where the user left it.
     *  Cleared on disconnect. */
    private static final Map<String, int[]> WINDOW_RECTS = new HashMap<>();

    /** Main thread: forget all window positions (disconnect). */
    public static void clearWindowCache() {
        WINDOW_RECTS.clear();
    }

    private static final float TITLE_BAR = 24f;
    private static final float CLOSE_BOX_W = 20f, CLOSE_BOX_MARGIN = 4f;
    private static final float WIN_PAD = 6f;   // window content inset (each side)
    private static final float WIN_GAP = 4f;   // title bar -> content gap
    private static final float FLOW_ROW_H = 34f;    // flow row stride
    private static final float FLOW_WIDGET_H = 30f; // widget height inside a flow row
    private static final float PROGRESS_H = 22f;
    private static final float SEP_H = 2f;
    private static final int ABS_DEFAULT_W = 12, ABS_DEFAULT_H = 10; // % when w/h omitted
    private static final int WIN_MAX_POS = 90, WIN_MIN_SIZE = 10;    // % clamps
    private static final int[] DEFAULT_WIN_RECT = {15, 15, 60, 60};  // % of panel

    private final Camera camera;
    private final NetClient net;
    private final int uiId;
    private final String title;
    private final int winWPct, winHPct; // 0 = default size
    private final List<Element> elements;
    private boolean serverClosed;
    private boolean closeSent;

    // Live element state (survives rebuilds; UI_UPDATE writes here).
    private final Map<String, String> dynText = new HashMap<>();     // label/button/field/progress text
    private final Map<String, Boolean> dynToggle = new HashMap<>();
    private final Map<String, Integer> dynChoice = new HashMap<>();  // selected index
    private final Map<String, String[]> choiceOptions = new HashMap<>();
    private final Map<String, Float> dynProgress = new HashMap<>();
    private final Map<String, BiConsumer<String, String>> updaters = new HashMap<>();
    // Registration order for the state flush.
    private final List<String> fieldIds = new ArrayList<>();
    private final List<String> toggleIds = new ArrayList<>();
    private final List<String> choiceIds = new ArrayList<>();
    // Live text fields, for the rebuild content snapshot.
    private final List<TextField> liveFields = new ArrayList<>();
    private final List<String> liveFieldIds = new ArrayList<>();

    // Widget model: root layer plus z-ordered windows (back -> front).
    private final List<Widget> rootWidgets = new ArrayList<>();
    private final List<WindowFrame> windows = new ArrayList<>();
    private final Set<String> hiddenWindows = new HashSet<>(); // [x]-closed, this UI instance
    private boolean layoutDirty = true;
    private int windowWidth, windowHeight;

    // Panel geometry, recomputed each build (drag converts px <-> %).
    private float panelX, panelY, panelW, panelH;

    // Active title-bar drag (mouse state is polled in render: the GUI
    // interface has no move/release events).
    private String dragId;
    private float grabDx, grabDy;

    /** A draggable window: chrome geometry plus its content widgets. */
    private static final class WindowFrame {
        final String id;
        final String title;
        final float[] barStart, barEnd; // declared title-bar colors; null = theme
        final int[] rect; // {x,y,w,h} % of panel (shared with WINDOW_RECTS)
        final List<Widget> widgets = new ArrayList<>();
        Area area;              // content layout area, set at build
        float px, py, pw, ph;   // window rect, px
        WindowFrame(String id, String title, int[] rect, float[] barStart, float[] barEnd) {
            this.id = id; this.title = title; this.rect = rect;
            this.barStart = barStart; this.barEnd = barEnd;
        }
        boolean titleBarContains(float mx, float my) {
            return mx >= px && mx < px + pw && my >= py && my < py + TITLE_BAR;
        }
        boolean closeBoxContains(float mx, float my) {
            return mx >= px + pw - CLOSE_BOX_W - CLOSE_BOX_MARGIN && mx < px + pw - CLOSE_BOX_MARGIN
                    && my >= py + 2f && my < py + TITLE_BAR - 2f;
        }
        boolean bodyContains(float mx, float my) {
            return mx >= px && mx < px + pw && my >= py && my < py + ph;
        }
    }

    /** Layout target: a box elements position against (the panel, or a
     *  window's content area), with flow-row geometry and cursor. */
    private static final class Area {
        final float ox, oy, w, h;       // box for absolute (at()) positions
        final float flowX, flowW;       // flow row geometry
        final List<Widget> widgets;
        float flowY;
        Area(float ox, float oy, float w, float h,
             float flowX, float flowY, float flowW, List<Widget> widgets) {
            this.ox = ox; this.oy = oy; this.w = w; this.h = h;
            this.flowX = flowX; this.flowY = flowY; this.flowW = flowW;
            this.widgets = widgets;
        }
    }

    private ServerUiScreen(Camera camera, NetClient net, int uiId, String title,
                           int winWPct, int winHPct, List<Element> elements) {
        this.camera = camera;
        this.net = net;
        this.uiId = uiId;
        this.title = title;
        this.winWPct = winWPct;
        this.winHPct = winHPct;
        this.elements = elements;
        int[] s = uiSize();
        this.windowWidth = s[0];
        this.windowHeight = s[1];
    }

    /** Main thread: open (or replace) the server-driven UI. */
    public static void open(Camera camera, NetClient net, int uiId, String title,
                            int wPct, int hPct, List<Element> elements) {
        if (current != null) {
            current.serverClosed = true; // replaced by the server: no "close"
            current.close();
        }
        ServerUiScreen s = new ServerUiScreen(camera, net, uiId, title,
                wPct, hPct, elements);
        current = s;
        UIManager.get().openGUI(s);
    }

    /** Main thread: the server closed the UI (no "close" event back). */
    public static void closeFromServer(int uiId) {
        if (current != null && current.uiId == uiId) {
            current.serverClosed = true;
            current.close();
        }
    }

    /** Main thread: in-place element update (UI_UPDATE). */
    public static void updateFromServer(int uiId, String elementId,
                                        String text, String value) {
        if (current != null && current.uiId == uiId) {
            current.applyUpdate(elementId, text, value);
        }
    }

    private void applyUpdate(String elementId, String text, String value) {
        BiConsumer<String, String> u = updaters.get(elementId);
        if (u != null) u.accept(text, value);
    }

    // ---------- layout ----------

    private void build(float w, float h) {
        // Snapshot typed text BEFORE the old widgets are dropped.
        for (int i = 0; i < liveFields.size(); i++) {
            dynText.put(liveFieldIds.get(i), liveFields.get(i).getText());
        }
        updaters.clear();
        fieldIds.clear(); toggleIds.clear(); choiceIds.clear();
        liveFields.clear(); liveFieldIds.clear();
        rootWidgets.clear(); windows.clear();

        float pad = 16f;
        boolean customSize = winWPct > 0 && winHPct > 0;

        int flowCount = 0;
        for (Element el : elements) {
            if (el.type != TYPE_WINDOW && el.windowId.isEmpty()
                    && el.x == 0 && el.y == 0 && el.w == 0 && el.h == 0) {
                flowCount++;
            }
        }

        if (customSize) {
            panelW = w * Math.min(100, winWPct) / 100f;
            panelH = h * Math.min(100, winHPct) / 100f;
        } else {
            panelW = Math.min(460f, w - 40f);
            panelH = pad * 2 + (title.isEmpty() ? 0f : 26f) + flowCount * FLOW_ROW_H;
        }
        panelX = (w - panelW) / 2f;
        panelY = (h - panelH) / 2f;

        rootWidgets.add(new Panel(panelX, panelY, panelW, panelH,
                Theme.PANEL[0], Theme.PANEL[1], Theme.PANEL[2], Theme.PANEL[3])
                .withBorder(2f, Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]));

        // Windows: declaration order is the initial z-order (later on
        // top); rects come from the per-connection cache so an app
        // reopens where the user left it.
        for (Element el : elements) {
            if (el.type != TYPE_WINDOW || hiddenWindows.contains(el.id)) continue;
            int[] rect = WINDOW_RECTS.computeIfAbsent(el.id, k ->
                    (el.x | el.y | el.w | el.h) != 0
                            ? new int[]{clampPct(el.x, WIN_MAX_POS), clampPct(el.y, WIN_MAX_POS),
                                    Math.max(WIN_MIN_SIZE, Math.min(100, el.w)),
                                    Math.max(WIN_MIN_SIZE, Math.min(100, el.h))}
                            : DEFAULT_WIN_RECT.clone());
            WindowFrame f = new WindowFrame(el.id, el.text, rect,
                    safeColor(el.value), safeColor(el.extra));
            f.px = panelX + panelW * rect[0] / 100f;
            f.py = panelY + panelH * rect[1] / 100f;
            f.pw = panelW * rect[2] / 100f;
            f.ph = panelH * rect[3] / 100f;
            float cx = f.px + WIN_PAD, cy = f.py + TITLE_BAR + WIN_GAP;
            float cw = Math.max(40f, f.pw - WIN_PAD * 2f);
            float ch = Math.max(30f, f.ph - TITLE_BAR - WIN_GAP - WIN_PAD);
            f.area = new Area(cx, cy, cw, ch, cx + 2f, cy + 4f, cw - 4f, f.widgets);
            windows.add(f);
        }

        Area rootArea = new Area(panelX, panelY, panelW, panelH,
                panelX + pad,
                panelY + pad + (title.isEmpty() ? 0f : 26f),
                panelW - pad * 2, rootWidgets);

        for (Element el : elements) {
            if (el.type == TYPE_WINDOW) continue;
            Area a = rootArea;
            if (!el.windowId.isEmpty()) {
                WindowFrame f = frameById(el.windowId);
                if (f == null) continue; // hidden or undeclared window
                a = f.area;
            }
            buildElement(a, el);
        }

        // Root title last: full-bleed root elements (wallpapers, chrome
        // rects) would otherwise paint over it.
        if (!title.isEmpty()) {
            rootWidgets.add(new Label(panelX, baselineFor(panelY, 26f), title)
                    .center(panelW));
        }
    }
    /** Applies a 0xRRGGBB text color to a widget (v15 theming). */
    private static void applyTextColor(int rgb, Label l) {
        l.color(((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f,
                (rgb & 255) / 255f, 1f);
    }

    /** Applies a 0xRRGGBB text color to a widget (v15 theming). */
    private static void applyTextColor(int rgb, Button b) {
        b.textColor(((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f,
                (rgb & 255) / 255f, 1f);
    }

    /** Parses an optional "#RRGGBB[AA]" window-chrome color; null/invalid
     *  (or empty) means "use the theme default". */
    private static float[] safeColor(String s) {
        if (s == null || s.isEmpty()) return null;
        try {
            return parseColor(s);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private void buildElement(Area a, Element el) {
        boolean absolute = !(el.x == 0 && el.y == 0 && el.w == 0 && el.h == 0);
        float ex, ey, ew, eh;
        if (absolute) {
            ex = a.ox + a.w * el.x / 100f;
            ey = a.oy + a.h * el.y / 100f;
            ew = a.w * (el.w > 0 ? el.w : ABS_DEFAULT_W) / 100f;
            eh = a.h * (el.h > 0 ? el.h : ABS_DEFAULT_H) / 100f;
        } else {
            ex = a.flowX; ey = a.flowY; ew = a.flowW; eh = FLOW_WIDGET_H;
        }

        switch (el.type) {
            case TYPE_LABEL: { // text draws by baseline, not top-left:
                               // center it in the element's box
                String text = dynText.getOrDefault(el.id, el.text);
                Label l = new Label(ex, baselineFor(ey, absolute ? eh : FLOW_ROW_H), text);
                if (el.color >= 0) applyTextColor(el.color, l);
                a.widgets.add(l);
                if (!el.id.isEmpty()) updaters.put(el.id, (t, v) -> {
                    if (t != null) { dynText.put(el.id, t); l.setText(t); }
                });
                break;
            }
            case TYPE_BUTTON: {
                String text = dynText.getOrDefault(el.id, el.text);
                Button b = new Button(ex, ey, ew, absolute ? eh : FLOW_WIDGET_H,
                        text, btn -> onButton(el.id));
                if (el.color >= 0) applyTextColor(el.color, b);
                a.widgets.add(b);
                if (!el.id.isEmpty()) updaters.put(el.id, (t, v) -> {
                    if (t != null) { dynText.put(el.id, t); b.setText(t); }
                });
                break;
            }
            case TYPE_TEXT_FIELD: {
                TextField tf = new TextField(ex, ey, ew, absolute ? eh : FLOW_WIDGET_H, el.text);
                tf.maxLength(Protocol.UI_MAX_TEXT);
                tf.setText(dynText.getOrDefault(el.id, el.value));
                a.widgets.add(tf);
                liveFields.add(tf);
                liveFieldIds.add(el.id);
                if (!el.id.isEmpty()) {
                    fieldIds.add(el.id);
                    updaters.put(el.id, (t, v) -> {
                        if (v != null) { dynText.put(el.id, v); tf.setText(v); }
                    });
                }
                break;
            }
            case TYPE_TOGGLE: {
                boolean state = dynToggle.getOrDefault(el.id, "true".equals(el.value));
                dynToggle.put(el.id, state);
                ToggleWidget tw = new ToggleWidget(ex, ey, ew, absolute ? eh : FLOW_WIDGET_H,
                        el.text, state,
                        () -> {
                            dynToggle.put(el.id, !dynToggle.get(el.id));
                            send(el.id, "toggle", dynToggle.get(el.id) ? "true" : "false");
                        },
                        () -> dynToggle.get(el.id));
                a.widgets.add(tw);
                toggleIds.add(el.id);
                updaters.put(el.id, (t, v) -> {
                    if (v != null) {
                        dynToggle.put(el.id, Boolean.parseBoolean(v));
                        tw.refresh();
                    }
                });
                break;
            }
            case TYPE_CHOICE: {
                String[] options = el.extra.split("\n");
                choiceOptions.put(el.id, options);
                int idx = dynChoice.getOrDefault(el.id, indexOf(options, el.value));
                dynChoice.put(el.id, idx);
                ChoiceWidget cw = new ChoiceWidget(ex, ey, ew, absolute ? eh : FLOW_WIDGET_H,
                        el.text, options,
                        () -> {
                            int next = (dynChoice.get(el.id) + 1) % options.length;
                            dynChoice.put(el.id, next);
                            send(el.id, "change", options[next]);
                        },
                        () -> dynChoice.get(el.id));
                a.widgets.add(cw);
                choiceIds.add(el.id);
                updaters.put(el.id, (t, v) -> {
                    if (v != null) {
                        int found = indexOf(options, v);
                        dynChoice.put(el.id, found);
                        cw.refresh();
                    }
                });
                break;
            }
            case TYPE_PROGRESS: {
                float frac = dynProgress.getOrDefault(el.id, parseFraction(el.value));
                dynProgress.put(el.id, frac);
                ProgressWidget pw = new ProgressWidget(ex,
                        ey + (absolute ? 0f : (FLOW_WIDGET_H - PROGRESS_H) / 2f), ew,
                        absolute ? eh : PROGRESS_H,
                        dynText.getOrDefault(el.id, el.text), frac);
                a.widgets.add(pw);
                updaters.put(el.id, (t, v) -> {
                    if (v != null) {
                        float f = parseFraction(v);
                        dynProgress.put(el.id, f);
                        pw.setFraction(f);
                    }
                    if (t != null) { dynText.put(el.id, t); pw.setLabel(t); }
                });
                break;
            }
            case TYPE_SPACER: // just the row advance (flow only)
                break;
            case TYPE_SEPARATOR: {
                Panel sep = new Panel(ex, absolute ? ey : ey + (FLOW_ROW_H - SEP_H) / 2f,
                        ew, absolute ? Math.max(SEP_H, eh) : SEP_H,
                        Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]);
                a.widgets.add(sep);
                break;
            }
            case TYPE_IMAGE: { // clickable when it has an id
                ImageWidget iw = new ImageWidget(ex, ey, ew, absolute ? eh : FLOW_WIDGET_H,
                        el.extra, el.id.isEmpty() ? null : () -> onButton(el.id));
                a.widgets.add(iw);
                if (!el.id.isEmpty()) updaters.put(el.id, (t, v) -> {
                    if (v != null) iw.setAsset(v);
                });
                break;
            }
            case TYPE_RECT: { // clickable when it has an id
                RectWidget rw = new RectWidget(ex, ey, ew, absolute ? eh : FLOW_WIDGET_H,
                        parseColor(el.value),
                        el.id.isEmpty() ? null : () -> onButton(el.id));
                a.widgets.add(rw);
                if (!el.id.isEmpty()) updaters.put(el.id, (t, v) -> {
                    if (v != null) rw.setColor(parseColor(v));
                });
                break;
            }
            default: break; // unknown types were dropped on parse
        }
        if (!absolute) a.flowY += FLOW_ROW_H;
    }

    /** Baseline y that vertically centers one line of text inside a box
     *  (widgets position by top-left; drawText draws by baseline). */
    private static float baselineFor(float boxY, float boxH) {
        float fh = GLUIRenderer.getFontHeight();
        return boxY + (boxH - fh) / 2f + fh * 0.75f;
    }

    private WindowFrame frameById(String id) {
        for (WindowFrame f : windows) {
            if (f.id.equals(id)) return f;
        }
        return null;
    }

    private static int clampPct(int v, int max) {
        return Math.max(0, Math.min(max, v));
    }

    // ---------- window manager ----------

    /** Brings a window to the front (render order reads the list live,
     *  so no rebuild is needed). */
    private void raise(WindowFrame f) {
        windows.remove(f);
        windows.add(f);
    }

    /** Drag target position (window origin px): clamp into the panel,
     *  rebuild only when the percent rect actually changes. */
    private void moveFrame(WindowFrame f, float newPx, float newPy) {
        int xPct = Math.round((newPx - panelX) / panelW * 100f);
        int yPct = Math.round((newPy - panelY) / panelH * 100f);
        xPct = Math.max(0, Math.min(100 - f.rect[2], xPct));
        yPct = Math.max(0, Math.min(100 - f.rect[3], yPct));
        if (xPct != f.rect[0] || yPct != f.rect[1]) {
            f.rect[0] = xPct;
            f.rect[1] = yPct;
            layoutDirty = true;
        }
    }

    private void drawChrome(WindowFrame f, boolean front, float mx, float my) {
        GLUIRenderer.drawPanel(f.px, f.py, f.pw, f.ph,
                Theme.PANEL[0], Theme.PANEL[1], Theme.PANEL[2], Theme.PANEL[3]);
        // Title bar: the window's DECLARED colors (a left-to-right gradient
        // when the plugin sent start+end, flat when equal) or the theme
        // default. The client renders data; the theme lives in the plugin.
        float[] bar = front ? Theme.BLUE : Theme.SUNKEN;
        if (front && f.barStart != null) {
            float[] end = f.barEnd != null ? f.barEnd : f.barStart;
            float slice = f.pw / 4f;
            for (int i = 0; i < 4; i++) {
                float t = i / 3f;
                GLUIRenderer.drawPanel(f.px + slice * i, f.py, slice + 1f, TITLE_BAR,
                        lerp(f.barStart[0], end[0], t),
                        lerp(f.barStart[1], end[1], t),
                        lerp(f.barStart[2], end[2], t), 1f);
            }
        } else {
            GLUIRenderer.drawPanel(f.px, f.py, f.pw, TITLE_BAR, bar[0], bar[1], bar[2], bar[3]);
        }
        for (Widget wgt : f.widgets) {
            wgt.update(mx, my);
            wgt.render();
        }
        // Title text and [x] sit above the window's own content.
        if (!f.title.isEmpty()) {
            GLUIRenderer.drawText(f.title, f.px + 8f, baselineFor(f.py, TITLE_BAR),
                    Theme.TEXT[0], Theme.TEXT[1], Theme.TEXT[2], Theme.TEXT[3]);
        }
        float bx = f.px + f.pw - CLOSE_BOX_W - CLOSE_BOX_MARGIN, by = f.py + 2f;
        float bs = TITLE_BAR - 4f;
        if (f.closeBoxContains(mx, my)) {
            GLUIRenderer.drawPanel(bx, by, CLOSE_BOX_W, bs, 0.75f, 0.25f, 0.22f, 1f);
        }
        float xw = GLUIRenderer.getTextWidth("x");
        GLUIRenderer.drawText("x", bx + (CLOSE_BOX_W - xw) / 2f, baselineFor(by, bs),
                Theme.TEXT[0], Theme.TEXT[1], Theme.TEXT[2], Theme.TEXT[3]);
        GLUIRenderer.drawBorder(f.px, f.py, f.pw, f.ph, 1f,
                Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]);
    }
    // ---------- GUI ----------

    @Override
    public void onOpen() {
        if (camera != null) camera.getInputHandler().paused = true;
    }

    @Override
    public void onTick(long tickDelta) {
        int[] size = uiSize();
        if (windowWidth != size[0] || windowHeight != size[1]) {
            windowWidth = size[0];
            windowHeight = size[1];
            layoutDirty = true; // rebuild layout on resize
        }
    }

    /** UI space is window coordinates (the mouse's space). The camera aspect
     *  is framebuffer-sized for the 3D pass and desyncs hitboxes on
     *  DPI-scaled displays. */
    private int[] uiSize() {
        long win = UIManager.get().getWindow();
        if (win == 0) return camera.getAspect();
        int[] w = new int[1], h = new int[1];
        GLFW.glfwGetWindowSize(win, w, h);
        return new int[]{w[0], h[0]};
    }

    @Override
    public void render() {
        long win = UIManager.get().getWindow();
        double[] mx = new double[1], my = new double[1];
        GLFW.glfwGetCursorPos(win, mx, my);
        float cursorX = (float) mx[0], cursorY = (float) my[0];

        // Drag: poll the button (no mouse-move/release events in GUI). Runs
        // before the layout check so a drag rebuild applies this frame.
        if (dragId != null) {
            if (GLFW.glfwGetMouseButton(win, GLFW.GLFW_MOUSE_BUTTON_LEFT)
                    == GLFW.GLFW_PRESS) {
                WindowFrame f = frameById(dragId);
                if (f != null) {
                    moveFrame(f, cursorX - grabDx, cursorY - grabDy);
                } else {
                    dragId = null;
                }
            } else {
                dragId = null;
            }
        }

        if (layoutDirty) {
            build(windowWidth, windowHeight);
            layoutDirty = false;
        }

        GLUIRenderer.setup2DRendering(windowWidth, windowHeight);
        for (Widget wgt : rootWidgets) {
            wgt.update(cursorX, cursorY);
            wgt.render();
        }
        for (int i = 0; i < windows.size(); i++) { // back -> front
            WindowFrame f = windows.get(i);
            drawChrome(f, i == windows.size() - 1, cursorX, cursorY);
        }
        GLUIRenderer.restore3DRendering();
    }

    @Override
    public void onMouseClick(int x, int y, int button) {
        // Windows front-to-back; a click anywhere in a window raises it.
        for (int i = windows.size() - 1; i >= 0; i--) {
            WindowFrame f = windows.get(i);
            if (button == 0 && f.closeBoxContains(x, y)) {
                hiddenWindows.add(f.id);
                send(f.id, "close", "window");
                layoutDirty = true;
                return;
            }
            if (f.titleBarContains(x, y)) {
                raise(f);
                if (button == 0) {
                    dragId = f.id;
                    grabDx = x - f.px;
                    grabDy = y - f.py;
                }
                return;
            }
            if (f.bodyContains(x, y)) {
                raise(f);
                clickWidgets(f.widgets, x, y, button);
                return;
            }
        }
        clickWidgets(rootWidgets, x, y, button);
    }

    /** Routes a click within one layer: focus follows the click for
     *  text fields; only the topmost hit widget fires. */
    private void clickWidgets(List<Widget> layer, int x, int y, int button) {
        Widget hit = null;
        for (int i = layer.size() - 1; i >= 0; i--) {
            Widget wgt = layer.get(i);
            if (wgt.isVisible() && wgt.contains(x, y)) { hit = wgt; break; }
        }
        for (TextField tf : liveFields) tf.setFocused(tf == hit);
        if (hit != null) hit.onClick(x, y, button);
    }

    @Override
    public void onKeyPress(int key) {
        for (int i = 0; i < liveFields.size(); i++) {
            if (liveFields.get(i).keyPress(key)) return;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) close();
    }

    @Override
    public void onCharTyped(int codepoint) {
        for (TextField tf : liveFields) tf.charTyped(codepoint);
    }

    @Override
    public void onClose() {
        if (camera != null) camera.getInputHandler().paused = false;
        if (!serverClosed && !closeSent) {
            closeSent = true;
            flushState();
            send("", "close", "");
        }
        if (current == this) current = null;
    }

    public void close() {
        UIManager.get().closeTopGUI();
    }

    // ---------- events back to the server ----------

    private void onButton(String id) {
        flushState();
        send(id, "click", "");
    }

    /** Sends every value-holding element's current state (before clicks
     *  and closes, so the server always sees complete form state). */
    private void flushState() {
        // Snapshot typed text FIRST: dynText only tracks UI_UPDATEs and
        // rebuilds, so without this a click would flush the STALE field
        // values (e.g. an empty command line) instead of what the player
        // actually typed.
        for (int i = 0; i < liveFields.size(); i++) {
            dynText.put(liveFieldIds.get(i), liveFields.get(i).getText());
        }
        for (String id : fieldIds) send(id, "text", dynText.getOrDefault(id, ""));
        for (String id : toggleIds) send(id, "toggle", dynToggle.get(id) ? "true" : "false");
        for (String id : choiceIds) {
            String[] options = choiceOptions.get(id);
            Integer idx = dynChoice.get(id);
            if (options != null && idx != null && idx >= 0 && idx < options.length) {
                send(id, "change", options[idx]);
            }
        }
    }

    private void send(String elementId, String action, String value) {
        if (net != null) net.sendUiEvent(uiId, elementId, action, value);
    }

    // ---------- helpers ----------

    private static int indexOf(String[] options, String value) {
        for (int i = 0; i < options.length; i++) {
            if (options[i].equals(value)) return i;
        }
        return 0;
    }

    private static float parseFraction(String s) {
        try {
            return Math.max(0f, Math.min(1f, Float.parseFloat(s)));
        } catch (NumberFormatException e) {
            return 0f;
        }
    }

    /** #RRGGBB or #RRGGBBAA -> {r,g,b,a} 0..1; theme panel on garbage. */
    private static float[] parseColor(String s) {
        try {
            String hex = s.startsWith("#") ? s.substring(1) : s;
            long rgb = Long.parseLong(hex, 16);
            if (hex.length() <= 6) {
                return new float[]{((rgb >> 16) & 0xff) / 255f,
                        ((rgb >> 8) & 0xff) / 255f, (rgb & 0xff) / 255f, 1f};
            }
            return new float[]{((rgb >> 24) & 0xff) / 255f,
                    ((rgb >> 16) & 0xff) / 255f, ((rgb >> 8) & 0xff) / 255f,
                    (rgb & 0xff) / 255f};
        } catch (RuntimeException e) {
            return new float[]{Theme.PANEL[0], Theme.PANEL[1], Theme.PANEL[2], Theme.PANEL[3]};
        }
    }

    /** On/off switch rendered as a button ("[x] label" / "[ ] label"). */
    private static final class ToggleWidget extends Button {
        private final String label;
        private final Runnable onFlip;
        private final Supplier<Boolean> state;

        ToggleWidget(float x, float y, float w, float h, String label, boolean initial,
                     Runnable onFlip, Supplier<Boolean> state) {
            super(x, y, w, h, "", null);
            this.label = label;
            this.onFlip = onFlip;
            this.state = state;
            refresh();
        }

        void refresh() {
            setText((state.get() ? "[x] " : "[ ] ") + label);
        }

        @Override
        public boolean onClick(float mouseX, float mouseY, int button) {
            if (button != 0) return false;
            onFlip.run();
            refresh();
            return true;
        }
    }

    /** Option picker rendered as a cycling button ("label: <option>"). */
    private static final class ChoiceWidget extends Button {
        private final String label;
        private final String[] options;
        private final Runnable onCycle;
        private final Supplier<Integer> idx;

        ChoiceWidget(float x, float y, float w, float h, String label, String[] options,
                     Runnable onCycle, Supplier<Integer> idx) {
            super(x, y, w, h, "", null);
            this.label = label;
            this.options = options;
            this.onCycle = onCycle;
            this.idx = idx;
            refresh();
        }

        void refresh() {
            int i = Math.floorMod(idx.get(), options.length);
            setText(label + ": " + options[i]);
        }

        @Override
        public boolean onClick(float mouseX, float mouseY, int button) {
            if (button != 0) return false;
            onCycle.run();
            refresh();
            return true;
        }
    }

    /** Progress bar (fraction 0..1) with a centered label and percent. */
    private static final class ProgressWidget extends Widget {
        private String label;
        private float fraction;

        ProgressWidget(float x, float y, float w, float h, String label, float fraction) {
            super(x, y, w, h);
            this.label = label;
            this.fraction = fraction;
        }

        void setFraction(float f) { fraction = Math.max(0f, Math.min(1f, f)); }
        void setLabel(String l) { label = l; }

        @Override
        protected void renderWidget() {
            GLUIRenderer.drawPanel(x, y, width, height,
                    Theme.SUNKEN[0], Theme.SUNKEN[1], Theme.SUNKEN[2], Theme.SUNKEN[3]);
            if (fraction > 0f) {
                GLUIRenderer.drawPanel(x, y, width * fraction, height,
                        Theme.BLUE[0], Theme.BLUE[1], Theme.BLUE[2], Theme.BLUE[3]);
            }
            GLUIRenderer.drawBorder(x, y, width, height, 1f,
                    Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]);
            String text = (label == null || label.isEmpty())
                    ? Math.round(fraction * 100f) + "%"
                    : label + "  " + Math.round(fraction * 100f) + "%";
            float tw = GLUIRenderer.getTextWidth(text);
            float th = GLUIRenderer.getFontHeight();
            GLUIRenderer.drawText(text, x + (width - tw) / 2f,
                    y + (height - th) / 2f + th * 0.75f,
                    Theme.TEXT[0], Theme.TEXT[1], Theme.TEXT[2], Theme.TEXT[3]);
        }
    }

    /** A server-pushed image asset; clickable images get a hover frame.
     *  Unknown/corrupt assets render a placeholder box. */
    private static final class ImageWidget extends Widget {
        private String assetId;
        private final Runnable onClick;

        ImageWidget(float x, float y, float w, float h, String assetId, Runnable onClick) {
            super(x, y, w, h);
            this.assetId = assetId;
            this.onClick = onClick;
        }

        void setAsset(String id) { assetId = id; }

        @Override
        protected void renderWidget() {
            Texture t = UiTextures.get(assetId);
            if (t != null && t.getWidth() > 0) {
                t.bind(); // uploads on first bind (render thread)
                GLUIRenderer.drawTextured(x, y, width, height);
            } else {
                GLUIRenderer.drawPanel(x, y, width, height,
                        Theme.SUNKEN[0], Theme.SUNKEN[1], Theme.SUNKEN[2], Theme.SUNKEN[3]);
                GLUIRenderer.drawBorder(x, y, width, height, 1f,
                        Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]);
            }
            if (onClick != null && hovered) {
                float[] c = Theme.BLUE;
        GLUIRenderer.drawBorder(x, y, width, height, 1f, c[0], c[1], c[2], c[3]);
            }
        }

        @Override
        public boolean onClick(float mouseX, float mouseY, int button) {
            if (button == 0 && onClick != null) { onClick.run(); return true; }
            return false;
        }
    }

    /** A solid-color rect; clickable rects get a hover frame. */
    private static final class RectWidget extends Widget {
        private float[] color;
        private final Runnable onClick;

        RectWidget(float x, float y, float w, float h, float[] color, Runnable onClick) {
            super(x, y, w, h);
            this.color = color;
            this.onClick = onClick;
        }

        void setColor(float[] c) { color = c; }

        @Override
        protected void renderWidget() {
            GLUIRenderer.drawPanel(x, y, width, height, color[0], color[1], color[2], color[3]);
            if (onClick != null && hovered) {
                float[] c = Theme.BLUE;
        GLUIRenderer.drawBorder(x, y, width, height, 1f, c[0], c[1], c[2], c[3]);
            }
        }

        @Override
        public boolean onClick(float mouseX, float mouseY, int button) {
            if (button == 0 && onClick != null) { onClick.run(); return true; }
            return false;
        }
    }
}
