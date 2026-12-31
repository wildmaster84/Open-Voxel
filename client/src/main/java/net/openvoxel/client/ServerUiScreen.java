package net.openvoxel.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

import org.lwjgl.glfw.GLFW;

import net.openvoxel.client.net.NetClient;
import net.openvoxel.engine.gui.GUI;
import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.item.Material;
import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.UIManager;
import net.openvoxel.engine.ui.WidgetHost;
import net.openvoxel.engine.ui.widgets.Button;
import net.openvoxel.engine.ui.widgets.Container;
import net.openvoxel.engine.ui.widgets.HBox;
import net.openvoxel.engine.ui.widgets.InventoryGrid;
import net.openvoxel.engine.ui.widgets.ItemSlot;
import net.openvoxel.engine.ui.widgets.MenuBackdrop;
import net.openvoxel.engine.ui.widgets.NetworkBackdrop;
import net.openvoxel.engine.ui.widgets.Panel;
import net.openvoxel.engine.ui.widgets.PingBars;
import net.openvoxel.engine.ui.widgets.PlayerPreview;
import net.openvoxel.engine.ui.widgets.ScaleBox;
import net.openvoxel.engine.ui.widgets.ScrollBox;
import net.openvoxel.engine.ui.widgets.TextField;
import net.openvoxel.engine.ui.widgets.VBox;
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
public final class ServerUiScreen extends GUI implements WidgetHost {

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
        // ---- v16 widget options (filled by NetClient after construction) ----
        public String bgColor = "";     // "#RRGGBB[AA]"; "" = theme default
        public String hoverColor = "";  // "#RRGGBB[AA]"; "" = theme default
        public int textScale = 100;     // percent, 50..250
        public int align = 0;           // label align: 0 left, 1 center, 2 right
        public int weight = 0;          // container child fill weight 0..100
        public int pad = 0;             // container child padding px 0..64
        public int crossAlign = 0;      // container cross-axis 0 fill 1 start 2 center 3 end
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
            TYPE_SEPARATOR = 8, TYPE_IMAGE = 9, TYPE_RECT = 10, TYPE_WINDOW = 11,
            TYPE_SLIDER = 12, TYPE_SCROLLBOX = 13, TYPE_INVENTORY_GRID = 14,
            TYPE_ITEM_SLOT = 15, TYPE_SCALEBOX = 16, TYPE_HBOX = 17, TYPE_VBOX = 18,
            TYPE_PANEL = 19, TYPE_PING_BARS = 20, TYPE_PLAYER_PREVIEW = 21,
            TYPE_MENU_BACKDROP = 22, TYPE_NETWORK_BACKDROP = 23;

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
    private static final float FLOW_GROUP_H = 120f; // group height inside a flow row
    private static final float DEFAULT_ROW_H = 30f; // stacking-container child height
    private static final float DEFAULT_COL_W = 80f; // HBox child width when w omitted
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
    private final Map<String, Float> dynSlider = new HashMap<>();    // 0..1
    private final Map<String, BiConsumer<String, String>> updaters = new HashMap<>();
    // Registration order for the state flush.
    private final List<String> fieldIds = new ArrayList<>();
    private final List<String> toggleIds = new ArrayList<>();
    private final List<String> choiceIds = new ArrayList<>();
    private final List<String> sliderIds = new ArrayList<>();
    // Live text fields, for the rebuild content snapshot.
    private final List<TextField> liveFields = new ArrayList<>();
    private final List<String> liveFieldIds = new ArrayList<>();
    // Live sliders, for the rebuild value snapshot.
    private final List<SliderWidget> liveSliders = new ArrayList<>();
    private final List<String> liveSliderIds = new ArrayList<>();

    // Widget model: root layer plus z-ordered windows (back -> front).
    private final List<Widget> rootWidgets = new ArrayList<>();
    private final List<WindowFrame> windows = new ArrayList<>();
    // Container groups declared by the UI (panel/scalebox/hbox/vbox/scrollbox).
    private final Map<String, Group> groups = new HashMap<>();
    private final Set<String> hiddenWindows = new HashSet<>(); // [x]-closed, this UI instance
    private InventoryBinder binder;                            // live inventory slots
    private IntConsumer outsideClickHook;                      // set by the binder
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

    // Layout kinds for an Area.
    private static final int LAYOUT_CANVAS = 0; // root/window: abs % of box, or flow rows
    private static final int LAYOUT_PANEL = 1;  // Panel: children relative to panel origin
    private static final int LAYOUT_SCALE = 2;  // ScaleBox: children in design px
    private static final int LAYOUT_VBOX = 3;
    private static final int LAYOUT_HBOX = 4;
    private static final int LAYOUT_SCROLL = 5;

    /** Layout target: a box elements position against (the panel, a window's
     *  content area, or a container group), with flow-row geometry and cursor. */
    private static final class Area {
        final float ox, oy, w, h;       // box for absolute (at()) positions
        final float flowX, flowW;       // flow row geometry
        final List<Widget> widgets;     // canvas target list (null for container areas)
        final Container container;      // container target (null for canvas areas)
        final int layout;
        final float designW, designH;   // ScaleBox design space
        float flowY;
        Area(float ox, float oy, float w, float h,
             float flowX, float flowY, float flowW, List<Widget> widgets) {
            this(ox, oy, w, h, flowX, flowY, flowW, widgets, null, LAYOUT_CANVAS, 0, 0);
        }
        Area(float ox, float oy, float w, float h,
             float flowX, float flowY, float flowW,
             List<Widget> widgets, Container container, int layout,
             float designW, float designH) {
            this.ox = ox; this.oy = oy; this.w = w; this.h = h;
            this.flowX = flowX; this.flowY = flowY; this.flowW = flowW;
            this.widgets = widgets;
            this.container = container;
            this.layout = layout;
            this.designW = designW; this.designH = designH;
        }
    }

    /** A declared container: its widget plus the layout area of its children. */
    private static final class Group {
        final String id;
        final int type;
        final Container container;
        final Area area;
        Group(String id, int type, Container container, Area area) {
            this.id = id; this.type = type;
            this.container = container; this.area = area;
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
        for (int i = 0; i < liveSliders.size(); i++) {
            dynSlider.put(liveSliderIds.get(i), liveSliders.get(i).getValue());
        }
        updaters.clear();
        fieldIds.clear(); toggleIds.clear(); choiceIds.clear(); sliderIds.clear();
        liveFields.clear(); liveFieldIds.clear();
        liveSliders.clear(); liveSliderIds.clear();
        rootWidgets.clear(); windows.clear(); groups.clear();

        float pad = 16f;
        boolean customSize = winWPct > 0 && winHPct > 0;

        float flowH = 0f;
        for (Element el : elements) {
            if (el.type != TYPE_WINDOW && el.windowId.isEmpty()
                    && el.x == 0 && el.y == 0 && el.w == 0 && el.h == 0) {
                flowH += isGroupType(el.type) ? FLOW_GROUP_H + 4f : FLOW_ROW_H;
            }
        }

        if (customSize) {
            panelW = w * Math.min(100, winWPct) / 100f;
            panelH = h * Math.min(100, winHPct) / 100f;
        } else {
            panelW = Math.min(460f, w - 40f);
            panelH = pad * 2 + (title.isEmpty() ? 0f : 26f) + flowH;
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
                a = areaById(el.windowId);
                if (a == null) continue; // hidden window or undeclared group
            }
            if (isGroupType(el.type)) buildGroup(a, el);
            else buildElement(a, el);
        }

        // Root title last: full-bleed root elements (wallpapers, chrome
        // rects) would otherwise paint over it.
        if (!title.isEmpty()) {
            rootWidgets.add(new TextWidget(panelX, panelY, panelW, 26f, title,
                    1f, 1, Theme.TEXT));
        }
    }

    private static boolean isGroupType(int type) {
        return type == TYPE_SCROLLBOX || type == TYPE_SCALEBOX || type == TYPE_HBOX
                || type == TYPE_VBOX || type == TYPE_PANEL;
    }

    private Area areaById(String id) {
        WindowFrame f = frameById(id);
        if (f != null) return f.area;
        Group g = groups.get(id);
        return g != null ? g.area : null;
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

    /** Computes an element's rect inside the area's coordinate space.
     *  Canvas areas give absolute px (or a flow row); Panel/ScaleBox areas
     *  give container-relative px (percent of the container box, or a flow
     *  row); stacking containers give the child's DESIRED size (weight and
     *  alignment are applied by the container's arrange). */
    private float[] rectFor(Area a, Element el, boolean group) {
        boolean absolute = !(el.x == 0 && el.y == 0 && el.w == 0 && el.h == 0);
        switch (a.layout) {
            case LAYOUT_VBOX: {
                float dw = el.w > 0 ? a.w * el.w / 100f : a.w;
                float dh = el.h > 0 ? a.h * el.h / 100f : (group ? FLOW_GROUP_H : DEFAULT_ROW_H);
                return new float[]{0f, 0f, dw, dh};
            }
            case LAYOUT_HBOX: {
                float dw = el.w > 0 ? a.w * el.w / 100f : DEFAULT_COL_W;
                float dh = el.h > 0 ? a.h * el.h / 100f : a.h;
                return new float[]{0f, 0f, dw, dh};
            }
            case LAYOUT_SCROLL: {
                float dh = el.h > 0 ? a.h * el.h / 100f : (group ? FLOW_GROUP_H : DEFAULT_ROW_H);
                return new float[]{0f, 0f, a.w, dh};
            }
            case LAYOUT_SCALE:
            case LAYOUT_PANEL: {
                if (absolute) {
                    return new float[]{a.w * el.x / 100f, a.h * el.y / 100f,
                            a.w * (el.w > 0 ? el.w : ABS_DEFAULT_W) / 100f,
                            a.h * (el.h > 0 ? el.h : ABS_DEFAULT_H) / 100f};
                }
                float y = a.flowY;
                a.flowY += group ? FLOW_GROUP_H + 4f : FLOW_ROW_H;
                return new float[]{2f, y, Math.max(0f, a.w - 4f),
                        group ? FLOW_GROUP_H : FLOW_WIDGET_H};
            }
            default: { // LAYOUT_CANVAS
                if (absolute) {
                    return new float[]{a.ox + a.w * el.x / 100f, a.oy + a.h * el.y / 100f,
                            a.w * (el.w > 0 ? el.w : ABS_DEFAULT_W) / 100f,
                            a.h * (el.h > 0 ? el.h : ABS_DEFAULT_H) / 100f};
                }
                float y = a.flowY;
                a.flowY += group ? FLOW_GROUP_H + 4f : FLOW_ROW_H;
                return new float[]{a.flowX, y, a.flowW,
                        group ? FLOW_GROUP_H : FLOW_WIDGET_H};
            }
        }
    }

    /** Adds a widget to the area: canvas lists take it as-is; container
     *  areas add it as a child and apply weight/padding/cross-align. */
    private void place(Area a, Element el, Widget wgt, float[] r) {
        if (a.container == null) {
            a.widgets.add(wgt);
            return;
        }
        a.container.addChild(wgt, el.weight / 100f);
        Container.Slot s = a.container.slot(wgt);
        if (s != null) {
            if (el.pad > 0) s.padding(el.pad);
            if (a.layout == LAYOUT_VBOX) s.hAlign = el.crossAlign;
            else if (a.layout == LAYOUT_HBOX) s.vAlign = el.crossAlign;
        }
        wgt.setBounds(r[0], r[1], r[2], r[3]);
    }

    /** Declares a container group: builds the container, attaches it to the
     *  parent area, and registers the layout area its children target. */
    private void buildGroup(Area parent, Element el) {
        float[] r = rectFor(parent, el, true);
        float designW = 0f, designH = 0f;
        Container c;
        switch (el.type) {
            case TYPE_SCROLLBOX: {
                ScrollBox sb = new ScrollBox(r[0], r[1], r[2], r[3]);
                sb.spacing(Math.max(0f, Math.min(64f,
                        parseFloat(kv(el.extra, "spacing"), 4f))));
                c = sb;
                break;
            }
            case TYPE_HBOX:
                c = new HBox(r[0], r[1], r[2], r[3]);
                break;
            case TYPE_VBOX:
                c = new VBox(r[0], r[1], r[2], r[3]);
                break;
            case TYPE_SCALEBOX: {
                designW = Math.max(16f, parseFloat(kv(el.extra, "w"), 854f));
                designH = Math.max(16f, parseFloat(kv(el.extra, "h"), 480f));
                c = new ScaleBox(r[0], r[1], r[2], r[3], designW, designH);
                break;
            }
            case TYPE_PANEL: {
                float[] bg = el.value.isEmpty() ? Theme.PANEL : parseColor(el.value);
                Panel p = new Panel(r[0], r[1], r[2], r[3], bg[0], bg[1], bg[2], bg[3]);
                String border = kv(el.extra, "border");
                if (border != null) {
                    float[] bc = parseColor(border);
                    float bw = Math.max(1f, parseFloat(kv(el.extra, "bw"), 1f));
                    p.withBorder(bw, bc[0], bc[1], bc[2], bc[3]);
                }
                c = p;
                break;
            }
            default:
                return;
        }
        place(parent, el, c, r);
        Area ga;
        switch (el.type) {
            case TYPE_SCROLLBOX:
                ga = new Area(0, 0, r[2], r[3], 0, 0, r[2], null, c, LAYOUT_SCROLL, 0, 0);
                break;
            case TYPE_HBOX:
                ga = new Area(0, 0, r[2], r[3], 0, 0, r[2], null, c, LAYOUT_HBOX, 0, 0);
                break;
            case TYPE_VBOX:
                ga = new Area(0, 0, r[2], r[3], 0, 0, r[2], null, c, LAYOUT_VBOX, 0, 0);
                break;
            case TYPE_SCALEBOX:
                ga = new Area(0, 0, designW, designH, 0, 0, designW, null, c,
                        LAYOUT_SCALE, designW, designH);
                break;
            default: // TYPE_PANEL
                ga = new Area(0, 0, r[2], r[3], 0, 0, r[2], null, c, LAYOUT_PANEL, 0, 0);
                break;
        }
        if (!el.id.isEmpty()) groups.put(el.id, new Group(el.id, el.type, c, ga));
    }

    private void buildElement(Area a, Element el) {
        float[] r = rectFor(a, el, false);
        float ex = r[0], ey = r[1], ew = r[2], eh = r[3];
        boolean absolute = !(el.x == 0 && el.y == 0 && el.w == 0 && el.h == 0);
        // Canvas/panel/scale flow rows center single-line text in the ROW.
        boolean flowRow = !absolute && (a.layout == LAYOUT_CANVAS
                || a.layout == LAYOUT_PANEL || a.layout == LAYOUT_SCALE);

        switch (el.type) {
            case TYPE_LABEL: {
                String text = dynText.getOrDefault(el.id, el.text);
                TextWidget l = new TextWidget(ex, ey, ew, flowRow ? FLOW_ROW_H : eh,
                        text, el.textScale / 100f, el.align, textColorOf(el));
                place(a, el, l, r);
                if (!el.id.isEmpty()) updaters.put(el.id, (t, v) -> {
                    if (t != null) { dynText.put(el.id, t); l.setText(t); }
                });
                break;
            }
            case TYPE_BUTTON: {
                String text = dynText.getOrDefault(el.id, el.text);
                Button b = new Button(ex, ey, ew, eh, text, btn -> onButton(el.id));
                applyButtonStyle(b, el);
                place(a, el, b, r);
                if (!el.id.isEmpty()) updaters.put(el.id, (t, v) -> {
                    if (t != null) { dynText.put(el.id, t); b.setText(t); }
                });
                break;
            }
            case TYPE_TEXT_FIELD: {
                TextField tf = new TextField(ex, ey, ew, eh, el.text);
                tf.maxLength(Protocol.UI_MAX_TEXT);
                tf.setText(dynText.getOrDefault(el.id, el.value));
                place(a, el, tf, r);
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
                ToggleWidget tw = new ToggleWidget(ex, ey, ew, eh,
                        el.text, state,
                        () -> {
                            dynToggle.put(el.id, !dynToggle.get(el.id));
                            send(el.id, "toggle", dynToggle.get(el.id) ? "true" : "false");
                        },
                        () -> dynToggle.get(el.id));
                applyButtonStyle(tw, el);
                place(a, el, tw, r);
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
                ChoiceWidget cw = new ChoiceWidget(ex, ey, ew, eh,
                        el.text, options,
                        () -> {
                            int next = (dynChoice.get(el.id) + 1) % options.length;
                            dynChoice.put(el.id, next);
                            send(el.id, "change", options[next]);
                        },
                        () -> dynChoice.get(el.id));
                applyButtonStyle(cw, el);
                place(a, el, cw, r);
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
                        ey + (flowRow ? (FLOW_WIDGET_H - PROGRESS_H) / 2f : 0f), ew,
                        flowRow ? PROGRESS_H : eh,
                        dynText.getOrDefault(el.id, el.text), frac);
                pw.textColor(textColorOf(el));
                pw.textScale(el.textScale / 100f);
                place(a, el, pw, r);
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
                Panel sep = new Panel(ex, flowRow ? ey + (FLOW_ROW_H - SEP_H) / 2f : ey,
                        ew, flowRow ? SEP_H : Math.max(SEP_H, eh),
                        Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]);
                place(a, el, sep, r);
                break;
            }
            case TYPE_IMAGE: { // clickable when it has an id
                ImageWidget iw = new ImageWidget(ex, ey, ew, eh,
                        el.extra, el.id.isEmpty() ? null : () -> onButton(el.id));
                place(a, el, iw, r);
                if (!el.id.isEmpty()) updaters.put(el.id, (t, v) -> {
                    if (v != null) iw.setAsset(v);
                });
                break;
            }
            case TYPE_RECT: { // clickable when it has an id
                RectWidget rw = new RectWidget(ex, ey, ew, eh,
                        parseColor(el.value),
                        el.id.isEmpty() ? null : () -> onButton(el.id));
                place(a, el, rw, r);
                if (!el.id.isEmpty()) updaters.put(el.id, (t, v) -> {
                    if (v != null) rw.setColor(parseColor(v));
                });
                break;
            }
            case TYPE_SLIDER: {
                String key = el.id;
                float init = key.isEmpty() ? parseFraction(el.value)
                        : dynSlider.computeIfAbsent(key, k -> parseFraction(el.value));
                SliderWidget sw = new SliderWidget(ex, ey, ew, eh, el.text, init, v -> {
                    if (!key.isEmpty()) {
                        dynSlider.put(key, v);
                        send(key, "change", formatFraction(v));
                    }
                });
                place(a, el, sw, r);
                liveSliders.add(sw);
                liveSliderIds.add(key);
                if (!key.isEmpty()) {
                    sliderIds.add(key);
                    updaters.put(key, (t, v) -> {
                        if (v != null) {
                            float f = parseFraction(v);
                            dynSlider.put(key, f);
                            sw.setValue(f);
                        }
                        if (t != null) sw.setLabel(t);
                    });
                }
                break;
            }
            case TYPE_INVENTORY_GRID: {
                String base = el.value;
                int start = 0;
                int colon = base.lastIndexOf(':');
                if (colon > 0) {
                    start = (int) parseFloat(base.substring(colon + 1), 0f);
                    base = base.substring(0, colon);
                }
                int count = (int) parseFloat(kv(el.extra, "count"), 9f);
                count = Math.max(1, Math.min(54, count));
                float slotSize = Math.max(8f, Math.min(64f,
                        parseFloat(kv(el.extra, "slotSize"), 30f)));
                float spacing = Math.max(0f, Math.min(32f,
                        parseFloat(kv(el.extra, "spacing"), 4f)));
                String dir = kv(el.extra, "dir");
                InventoryGrid g = new InventoryGrid(ex, ey, ew, eh, count)
                        .slotBase(base, start)
                        .slotSize(slotSize)
                        .spacing(spacing)
                        .direction(dir == null ? "horizontal" : dir);
                place(a, el, g, r);
                break;
            }
            case TYPE_ITEM_SLOT: {
                ItemSlot slot = new ItemSlot(ex, ey, ew, eh, s -> {});
                applyItemSlot(slot, el.value);
                if (!el.id.isEmpty() && slot.slotId() == null) {
                    // id'd static slot: a click reports back to the plugin
                    slot.clickHandler((s, btn) -> {
                        flushState();
                        send(el.id, "click", btn == 1 ? "right" : "");
                    });
                }
                place(a, el, slot, r);
                if (!el.id.isEmpty()) {
                    updaters.put(el.id, (t, v) -> {
                        if (v != null) applyItemSlot(slot, v);
                    });
                }
                break;
            }
            case TYPE_PING_BARS: {
                PingBars pb = new PingBars(ex, ey).level((int) parseFloat(el.value, 5f));
                pb.setBounds(ex, ey, ew, eh);
                if (el.color >= 0) {
                    pb.color(((el.color >> 16) & 255) / 255f,
                            ((el.color >> 8) & 255) / 255f,
                            (el.color & 255) / 255f);
                }
                place(a, el, pb, r);
                if (!el.id.isEmpty()) updaters.put(el.id, (t, v) -> {
                    if (v != null) pb.level((int) parseFloat(v, 0f));
                });
                break;
            }
            case TYPE_PLAYER_PREVIEW: {
                PlayerPreview pp = new PlayerPreview(ex, ey, ew, eh);
                String model = kv(el.extra, "model");
                if (model != null) pp.model(model);
                String skin = kv(el.extra, "skin");
                if (skin != null) pp.skin(skin);
                String pose = kv(el.extra, "pose");
                if (pose != null) pp.pose(pose);
                String spin = kv(el.extra, "spin");
                if (spin != null) pp.spin(Boolean.parseBoolean(spin));
                String yaw = kv(el.extra, "yaw");
                if (yaw != null) pp.yaw(parseFloat(yaw, 0f));
                String zoom = kv(el.extra, "zoom");
                if (zoom != null) pp.zoom(parseFloat(zoom, 1f));
                place(a, el, pp, r);
                break;
            }
            case TYPE_MENU_BACKDROP:
                place(a, el, new MenuBackdrop(ex, ey, ew, eh), r);
                break;
            case TYPE_NETWORK_BACKDROP:
                place(a, el, new NetworkBackdrop(ex, ey, ew, eh), r);
                break;
            default: break; // unknown types were dropped on parse
        }
    }

    /** Applies the shared button-family styling options (text color, text
     *  scale, background/hover colors). */
    private static void applyButtonStyle(Button b, Element el) {
        if (el.color >= 0) applyTextColor(el.color, b);
        if (el.textScale != 100) b.textScale(el.textScale / 100f);
        float[] bg = safeColor(el.bgColor);
        float[] hv = safeColor(el.hoverColor);
        if (bg != null || hv != null) {
            float[] b0 = bg != null ? bg : Theme.PANEL;
            float[] h0 = hv != null ? hv : Theme.HOVER;
            b.colors(b0[0], b0[1], b0[2], b0[3], h0[0], h0[1], h0[2], h0[3]);
        }
    }

    private static float[] textColorOf(Element el) {
        if (el.color < 0) return Theme.TEXT;
        return new float[]{((el.color >> 16) & 255) / 255f,
                ((el.color >> 8) & 255) / 255f, (el.color & 255) / 255f, 1f};
    }

    /** Fills an ItemSlot from its value spec: a binding ("player:3",
     *  "container:0", "main_hand", "off_hand") for live slots, or
     *  "item:<material>[:<count>]" for a static display item. */
    private static void applyItemSlot(ItemSlot slot, String spec) {
        if (spec == null || spec.isEmpty()) {
            slot.setSlotId(null);
            slot.clear();
            return;
        }
        if (spec.startsWith("item:")) {
            String rest = spec.substring(5);
            int count = 1;
            int ci = rest.lastIndexOf(':');
            if (ci > 0) {
                count = (int) parseFloat(rest.substring(ci + 1), 1f);
                rest = rest.substring(0, ci);
            }
            Material mat = Material.byName(rest);
            slot.setSlotId(null);
            if (mat != null) {
                slot.stack(new ItemStack(mat, Math.max(1, Math.min(64, count))));
            } else {
                slot.clear();
            }
            return;
        }
        slot.stack(null);
        slot.setSlotId(spec);
    }

    /** Value of {@code key} in a "k=v;k=v" option string, or null. */
    private static String kv(String extra, String key) {
        if (extra == null || extra.isEmpty()) return null;
        int n = extra.length();
        int i = 0;
        while (i < n) {
            int semi = extra.indexOf(';', i);
            if (semi < 0) semi = n;
            int eq = extra.indexOf('=', i);
            if (eq > 0 && eq < semi
                    && eq - i == key.length()
                    && extra.regionMatches(i, key, 0, key.length())) {
                return extra.substring(eq + 1, semi).trim();
            }
            i = semi + 1;
        }
        return null;
    }

    private static float parseFloat(String s, float def) {
        if (s == null || s.isEmpty()) return def;
        try {
            return Float.parseFloat(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static String formatFraction(float v) {
        return String.format(java.util.Locale.ROOT, "%.3f", v);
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
        binder = InventoryBinder.attach(this);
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
        if (!clickWidgets(rootWidgets, x, y, button) && outsideClickHook != null) {
            boolean inside = false;
            for (Widget wgt : rootWidgets) {
                if (wgt.isVisible() && wgt.contentContains(x, y)) { inside = true; break; }
            }
            if (!inside) outsideClickHook.accept(button);
        }
    }

    /** Routes a click within one layer: focus follows the click for
     *  text fields; only the topmost hit widget fires. */
    private boolean clickWidgets(List<Widget> layer, int x, int y, int button) {
        Widget hit = null;
        for (int i = layer.size() - 1; i >= 0; i--) {
            Widget wgt = layer.get(i);
            if (wgt.isVisible() && wgt.contains(x, y)) { hit = wgt; break; }
        }
        for (TextField tf : liveFields) tf.setFocused(tf == hit);
        if (hit != null) return hit.onClick(x, y, button);
        return false;
    }

    @Override
    public void onScroll(int x, int y, double dy) {
        for (int i = windows.size() - 1; i >= 0; i--) {
            WindowFrame f = windows.get(i);
            if (f.bodyContains(x, y)) {
                for (int j = f.widgets.size() - 1; j >= 0; j--) {
                    if (f.widgets.get(j).onScroll(x, y, dy)) return;
                }
                return;
            }
        }
        for (int i = rootWidgets.size() - 1; i >= 0; i--) {
            if (rootWidgets.get(i).onScroll(x, y, dy)) return;
        }
    }

    @Override
    public <T extends Widget> List<T> widgetsOf(Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Widget wgt : rootWidgets) wgt.collectOf(type, out);
        for (WindowFrame f : windows) {
            for (Widget wgt : f.widgets) wgt.collectOf(type, out);
        }
        return out;
    }

    @Override
    public void setOutsideClickHook(IntConsumer hook) {
        outsideClickHook = hook;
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
        if (binder != null) { binder.detach(); binder = null; }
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
        for (String id : sliderIds) {
            Float v = dynSlider.get(id);
            if (v != null) send(id, "change", formatFraction(v));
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

    /** Text line drawn centered vertically in its own box, with optional
     *  scale and horizontal alignment. Works in any layout (canvas or
     *  container), unlike Label which draws at an absolute baseline. */
    private static final class TextWidget extends Widget {
        private String text;
        private final float scale;
        private final int align;
        private final float[] color;

        TextWidget(float x, float y, float w, float h, String text,
                   float scale, int align, float[] color) {
            super(x, y, w, h);
            this.text = text == null ? "" : text;
            this.scale = scale <= 0f ? 1f : scale;
            this.align = align;
            this.color = color;
        }

        void setText(String t) { text = t == null ? "" : t; }

        @Override
        protected void renderWidget() {
            if (text.isEmpty()) return;
            float tw = GLUIRenderer.getTextWidth(text) * scale;
            float tx = align == 1 ? x + (width - tw) / 2f
                    : align == 2 ? x + width - tw : x;
            float fh = GLUIRenderer.getFontHeight() * scale;
            float ty = y + (height - fh) / 2f + fh * 0.75f;
            GLUIRenderer.drawText(text, tx, ty, scale,
                    color[0], color[1], color[2], color[3]);
        }
    }

    /** Horizontal slider (0..1). Dragging scrubs the value live; the
     *  release fires one "change" event with the fraction ("0.000".."1.000"). */
    private static final class SliderWidget extends Widget {
        private String label;
        private float value;
        private boolean dragging;
        private boolean dragMoved;
        private final java.util.function.Consumer<Float> onChange;

        SliderWidget(float x, float y, float w, float h, String label, float value,
                     java.util.function.Consumer<Float> onChange) {
            super(x, y, w, h);
            this.label = label == null ? "" : label;
            this.value = clamp01(value);
            this.onChange = onChange;
        }

        float getValue() { return value; }
        void setValue(float v) { value = clamp01(v); }
        void setLabel(String l) { label = l == null ? "" : l; }

        private static float clamp01(float v) {
            return v < 0f ? 0f : (v > 1f ? 1f : v);
        }

        private float labelWidth() {
            return Math.min(width * 0.5f, GLUIRenderer.getTextWidth(label) + 2f);
        }
        private float trackX() {
            return label.isEmpty() ? x : x + labelWidth() + 6f;
        }
        private float trackW() {
            return Math.max(8f, width - (label.isEmpty() ? 0f : labelWidth() + 6f));
        }

        @Override
        public boolean onClick(float mouseX, float mouseY, int button) {
            if (button != 0) return false;
            dragging = true;
            dragMoved = false;
            scrubTo(mouseX);
            return true;
        }

        @Override
        public void update(float mouseX, float mouseY) {
            super.update(mouseX, mouseY);
            if (!dragging) return;
            long win = UIManager.get().getWindow();
            if (win != 0 && GLFW.glfwGetMouseButton(win, GLFW.GLFW_MOUSE_BUTTON_LEFT)
                    == GLFW.GLFW_PRESS) {
                scrubTo(mouseX);
            } else {
                dragging = false;
                if (dragMoved && onChange != null) {
                    dragMoved = false;
                    onChange.accept(value);
                }
            }
        }

        private void scrubTo(float mouseX) {
            float v = clamp01((mouseX - trackX()) / trackW());
            if (Math.abs(v - value) > 0.0005f) {
                value = v;
                dragMoved = true;
            }
        }

        @Override
        protected void renderWidget() {
            if (!label.isEmpty()) {
                float fh = GLUIRenderer.getFontHeight();
                GLUIRenderer.drawText(label, x, y + (height - fh) / 2f + fh * 0.75f,
                        Theme.TEXT[0], Theme.TEXT[1], Theme.TEXT[2], Theme.TEXT[3]);
            }
            float tx = trackX(), tw = trackW();
            float trackH = Math.min(8f, Math.max(2f, height * 0.4f));
            float ty = y + (height - trackH) / 2f;
            GLUIRenderer.drawPanel(tx, ty, tw, trackH,
                    Theme.SUNKEN[0], Theme.SUNKEN[1], Theme.SUNKEN[2], Theme.SUNKEN[3]);
            float fillW = value * tw;
            if (fillW > 0f) {
                GLUIRenderer.drawPanel(tx, ty, fillW, trackH,
                        Theme.BLUE[0], Theme.BLUE[1], Theme.BLUE[2], Theme.BLUE[3]);
            }
            float[] bc = hovered || dragging ? Theme.BLUE : Theme.BORDER;
            GLUIRenderer.drawBorder(tx, ty, tw, trackH, 1f, bc[0], bc[1], bc[2], bc[3]);
            float knobW = Math.min(10f, Math.max(4f, height * 0.5f));
            float kx = tx + fillW - knobW / 2f;
            GLUIRenderer.drawPanel(kx, y, knobW, height,
                    Theme.TEXT[0], Theme.TEXT[1], Theme.TEXT[2], Theme.TEXT[3]);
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
        private float[] textColor = Theme.TEXT;
        private float textScale = 1f;

        ProgressWidget(float x, float y, float w, float h, String label, float fraction) {
            super(x, y, w, h);
            this.label = label;
            this.fraction = fraction;
        }

        void setFraction(float f) { fraction = Math.max(0f, Math.min(1f, f)); }
        void setLabel(String l) { label = l; }
        void textColor(float[] c) { if (c != null) textColor = c; }
        void textScale(float s) { if (s > 0f) textScale = s; }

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
            float tw = GLUIRenderer.getTextWidth(text) * textScale;
            float th = GLUIRenderer.getFontHeight() * textScale;
            GLUIRenderer.drawText(text, x + (width - tw) / 2f,
                    y + (height - th) / 2f + th * 0.75f, textScale,
                    textColor[0], textColor[1], textColor[2], textColor[3]);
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
