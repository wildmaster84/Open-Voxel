package net.openvoxel.builder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.openvoxel.engine.world.block.Block;

/**
 * Design-time description of one widget: identity, rect, anchor, slot data
 * (when nested in a box container), children (when it IS a container), and
 * a type-specific property bag (all strings; parsed on use).
 */
public class WidgetModel {

    public String type; // button | label | panel | window | textfield | image | checkbox | slider | vbox | hbox | spacer | itemslot | invgrid | pingbars
    public String id;
    public float x, y, width, height;
    /** tl tc tr / cl c cr / bl bc br -- which canvas edge the position is relative to. */
    public String anchor = "tl";
    public boolean visible = true;

    // slot data (meaningful only when parent is a VBox/HBox)
    public float slotWeight = 0;
    public float slotPad = 0;
    public String slotHAlign = "fill"; // fill | start | center | end
    public String slotVAlign = "fill";

    public final Map<String, String> props = new LinkedHashMap<>();
    public final List<WidgetModel> children = new ArrayList<>();
    /** Owning container model; null = canvas root. Rewired by ScreenModel.fixParents. */
    public transient WidgetModel parent;

    public boolean isContainer() {
        return type.equals("vbox") || type.equals("hbox")
                || type.equals("panel") || type.equals("window") || type.equals("scrollbox");
    }

    /** Canvas containers (Panel, Window): children own panel-relative
     *  positions that travel and scale with the container. */
    public boolean isCanvasContainer() {
        return type.equals("panel") || type.equals("window");
    }

    /** Panel canvas children scale with the panel: reposition and resize every
     *  canvas child (and nested panels recursively) by the panel's size ratio.
     *  Box subtrees are scaled as units; their slotted children reflow. */
    public static void scaleCanvasTree(WidgetModel panel, float oldX, float oldY,
                                       float newX, float newY, float rx, float ry) {
        for (WidgetModel c : panel.children) {
            float cOldX = c.x, cOldY = c.y;
            float cNewX = newX + (cOldX - oldX) * rx;
            float cNewY = newY + (cOldY - oldY) * ry;
            c.x = cNewX;
            c.y = cNewY;
            c.width = Math.max(4, c.width * rx);
            c.height = Math.max(4, c.height * ry);
            if (c.isCanvasContainer()) {
                scaleCanvasTree(c, cOldX, cOldY, cNewX, cNewY, rx, ry);
            }
        }
    }

    /** Move a panel: its canvas children (and nested panels, recursively)
     *  keep their positions relative to it. */
    public static void translateCanvasTree(WidgetModel panel, float dx, float dy) {
        for (WidgetModel c : panel.children) {
            c.x += dx;
            c.y += dy;
            if (c.isCanvasContainer()) translateCanvasTree(c, dx, dy);
        }
    }

    public static WidgetModel create(String type, String id, float x, float y) {
        WidgetModel m = new WidgetModel();
        m.type = type;
        m.id = id;
        m.x = x;
        m.y = y;
        switch (type) {
            case "button":
                m.width = 200; m.height = 36;
                m.props.put("text", "Button");
                m.props.put("action", "");
                m.props.put("bg", "PANEL");
                m.props.put("hover", "HOVER");
                m.props.put("textScale", "1");
                break;
            case "label":
                m.width = 120; m.height = 18;
                m.props.put("text", "Label");
                m.props.put("color", "TEXT");
                m.props.put("center", "false");
                m.props.put("textScale", "1");
                m.props.put("align", "left");
                break;
            case "panel":
                m.width = 160; m.height = 120;
                m.props.put("bg", "PANEL");
                m.props.put("border", "BORDER");
                m.props.put("borderWidth", "2");
                break;
            case "window":
                m.width = 280; m.height = 200;
                m.props.put("title", "Window");
                m.props.put("bg", "PANEL");
                m.props.put("border", "BORDER");
                m.props.put("borderWidth", "2");
                m.props.put("closable", "true");
                break;
            case "textfield":
                m.width = 240; m.height = 32;
                m.props.put("placeholder", "Type here...");
                m.props.put("text", "");
                m.props.put("maxLength", "64");
                break;
            case "image":
                m.width = 64; m.height = 64;
                m.props.put("src", "textures/icon.png");
                break;
            case "checkbox":
                m.width = 160; m.height = 24;
                m.props.put("text", "Checkbox");
                m.props.put("checked", "false");
                m.props.put("action", "");
                break;
            case "slider":
                m.width = 200; m.height = 24;
                m.props.put("min", "0");
                m.props.put("max", "100");
                m.props.put("value", "50");
                m.props.put("action", "");
                break;
            case "vbox":
                m.width = 240; m.height = 180;
                break;
            case "scrollbox":
                m.width = 260; m.height = 200;
                m.props.put("spacing", "4");
                m.props.put("barWidth", "6");       // scrollbar thickness (px)
                m.props.put("barColor", "BORDER@0.4");  // track color (THEME@alpha or #RRGGBBAA)
                m.props.put("thumbColor", "HOVER@0.9"); // thumb color
                m.props.put("thumbMin", "16");      // shortest thumb length (px)
                break;
            case "hbox":
                m.width = 320; m.height = 48;
                break;
            case "spacer":
                m.width = 40; m.height = 40;
                m.slotWeight = 1; // spacers usually fill
                break;
            case "itemslot":
                m.width = 48; m.height = 48;
                m.props.put("item", ""); // block name (e.g. DIRT); empty = empty slot
                m.props.put("count", "0");
                m.props.put("action", "");
                // live binding address (player:12, container:3, main_hand,
                // off_hand); empty = manual/design-only slot
                m.props.put("slotId", "");
                break;
            case "invgrid":
                // 10 slots in a row by default; slots keep slotSize when the
                // grid or its panel is resized (never stretched)
                m.props.put("count", "10");
                m.props.put("direction", "horizontal"); // horizontal | vertical
                m.props.put("slotSize", "30");
                m.props.put("spacing", "4");
                m.props.put("slotBase", "player"); // slot address prefix; empty = unbound
                m.props.put("slotStart", "0");
                m.fitInventoryGrid();
                break;
            case "playerpreview":
                m.width = 72; m.height = 120;
                m.props.put("pose", "idle"); // idle | walk | run
                m.props.put("spin", "true");
                m.props.put("yaw", "180");
                m.props.put("zoom", "1");  // camera distance; >1 = more headroom
                m.props.put("skin", "");  // texture path; empty = default
                m.props.put("model", ""); // .bbmodel path; empty = default player model
                break;
            case "pingbars":
                m.width = 24; m.height = 15;
                m.props.put("level", "5");
                m.props.put("color", "GREEN");
                break;
            default:
                throw new IllegalArgumentException("unknown widget type: " + type);
        }
        return m;
    }

    /** Default props for a type, so the inspector can show rows for props
     *  that were added after a project was saved. */
    public static java.util.Map<String, String> defaultProps(String type) {
        try {
            return create(type, "_", 0, 0).props;
        } catch (IllegalArgumentException e) {
            return java.util.Collections.emptyMap();
        }
    }

    public String prop(String key) {
        return props.getOrDefault(key, "");
    }

    /** Natural box of an invgrid model: the exact strip the slots occupy.
     *  Called on create and whenever a layout prop changes -- the box is
     *  derived from count/slotSize/spacing, not the other way round. */
    public void fitInventoryGrid() {
        if (!type.equals("invgrid")) return;
        int count = Math.max(1, (int) WidgetFactory.parseFloat(prop("count"), 10f));
        boolean vertical = "vertical".equalsIgnoreCase(prop("direction").trim());
        float ss = Math.max(4f, WidgetFactory.parseFloat(prop("slotSize"), 30f));
        float sp = Math.max(0f, WidgetFactory.parseFloat(prop("spacing"), 4f));
        float strip = count * ss + Math.max(0, count - 1) * sp;
        width = vertical ? ss : strip;
        height = vertical ? strip : ss;
    }

    /** Deep copy (children included) with a new id; offset for paste visibility. */
    public WidgetModel copy(String newId) {
        WidgetModel m = new WidgetModel();
        m.type = type;
        m.id = newId;
        m.x = x + 8; m.y = y + 8;
        m.width = width; m.height = height;
        m.anchor = anchor;
        m.visible = visible;
        m.slotWeight = slotWeight;
        m.slotPad = slotPad;
        m.slotHAlign = slotHAlign;
        m.slotVAlign = slotVAlign;
        m.props.putAll(props);
        return m;
    }

    /** Deep copy of the subtree under newIds generated by gen. */
    public WidgetModel copyTree(java.util.function.Function<String, String> idGen) {
        WidgetModel m = copy(idGen.apply(type));
        for (WidgetModel c : children) {
            WidgetModel cc = c.copyTree(idGen);
            cc.parent = m;
            m.children.add(cc);
        }
        return m;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        o.put("type", type);
        o.put("id", id);
        o.put("x", x);
        o.put("y", y);
        o.put("w", width);
        o.put("h", height);
        o.put("anchor", anchor);
        o.put("visible", visible);
        if (slotWeight != 0) o.put("slotWeight", slotWeight);
        if (slotPad != 0) o.put("slotPad", slotPad);
        if (!slotHAlign.equals("fill")) o.put("slotHAlign", slotHAlign);
        if (!slotVAlign.equals("fill")) o.put("slotVAlign", slotVAlign);
        o.put("props", new JSONObject(props));
        if (!children.isEmpty()) {
            JSONArray arr = new JSONArray();
            for (WidgetModel c : children) arr.put(c.toJson());
            o.put("children", arr);
        }
        return o;
    }

    public static WidgetModel fromJson(JSONObject o) {
        WidgetModel m = new WidgetModel();
        m.type = o.getString("type");
        m.id = o.getString("id");
        m.x = o.getFloat("x");
        m.y = o.getFloat("y");
        m.width = o.getFloat("w");
        m.height = o.getFloat("h");
        m.anchor = o.optString("anchor", "tl");
        m.visible = o.optBoolean("visible", true);
        m.slotWeight = o.optFloat("slotWeight", 0);
        m.slotPad = o.optFloat("slotPad", 0);
        m.slotHAlign = o.optString("slotHAlign", "fill");
        m.slotVAlign = o.optString("slotVAlign", "fill");
        JSONObject p = o.optJSONObject("props");
        if (p != null) {
            for (String k : p.keySet()) m.props.put(k, p.optString(k));
        }
        JSONArray arr = o.optJSONArray("children");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                WidgetModel c = fromJson(arr.getJSONObject(i));
                c.parent = m;
                m.children.add(c);
            }
        }
        return m;
    }
}
