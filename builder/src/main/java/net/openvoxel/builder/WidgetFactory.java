package net.openvoxel.builder;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.widgets.Button;
import net.openvoxel.engine.ui.widgets.Checkbox;
import net.openvoxel.engine.ui.widgets.Container;
import net.openvoxel.engine.ui.widgets.HBox;
import net.openvoxel.engine.ui.widgets.Image;
import net.openvoxel.engine.ui.widgets.Label;
import net.openvoxel.engine.ui.widgets.Panel;
import net.openvoxel.engine.ui.widgets.Slider;
import net.openvoxel.engine.ui.widgets.Spacer;
import net.openvoxel.engine.ui.widgets.TextField;
import net.openvoxel.engine.ui.widgets.VBox;
import net.openvoxel.engine.ui.widgets.Window;
import net.openvoxel.engine.ui.widgets.Widget;

import java.util.Map;
import net.openvoxel.engine.world.block.Block;

/**
 * Instantiates the REAL engine widgets from design models, so the canvas
 * preview is pixel-identical to what the game renders -- containers lay
 * their children out exactly as they will at runtime. (ox, oy) is the
 * design-area origin on screen; s is the design-to-screen scale.
 *
 * When a boundsMap is given, every created widget is recorded under its
 * model so the canvas can draw selection chrome at the ARRANGED position
 * (box children move every frame; their model x/y is not authoritative).
 */
public final class WidgetFactory {

    /** Shared image textures (widgets rebuild per frame; decode once). */
    private static final Map<String, net.openvoxel.engine.rendering.Texture> IMAGE_TEXTURES =
            new java.util.HashMap<>();
    /** src -> last failure time; retried after a delay so transient
     *  failures (jar replaced mid-session, file copied in later) heal. */
    private static final Map<String, Long> FAILED_IMAGES = new java.util.HashMap<>();

    private WidgetFactory() {}

    public static Widget create(WidgetModel m, float ox, float oy, float s,
                                Map<WidgetModel, Widget> boundsMap) {
        float x = ox + m.x * s, y = oy + m.y * s;
        float w = m.width * s, h = m.height * s;
        Widget result;
        switch (m.type) {
            case "button": {
                Button b = new Button(x, y, w, h, m.prop("text"), btn -> {});
                ColorValue bg = ColorValue.parse(m.prop("bg"), Theme.PANEL);
                ColorValue hv = ColorValue.parse(m.prop("hover"), Theme.HOVER);
                b.colors(bg.r, bg.g, bg.b, bg.a, hv.r, hv.g, hv.b, hv.a);
                b.textScale(parseFloat(m.prop("textScale"), 1f));
                result = b;
                break;
            }
            case "label": {
                Label l = new Label(x, y, m.prop("text"));
                ColorValue c = ColorValue.parse(m.prop("color"), Theme.TEXT);
                l.color(c.r, c.g, c.b, c.a);
                l.textScale(parseFloat(m.prop("textScale"), 1f));
                l.align("right".equals(m.prop("align")) ? Label.ALIGN_RIGHT
                        : "center".equals(m.prop("align")) ? Label.ALIGN_CENTER
                        : Label.ALIGN_LEFT);
                // center prop is a canvas-level trick; in boxes the slot aligns
                if (m.parent == null && Boolean.parseBoolean(m.prop("center"))) l.center(w);
                result = l;
                break;
            }
            case "panel": {
                ColorValue bg = ColorValue.parse(m.prop("bg"), Theme.PANEL);
                Panel p = new Panel(x, y, w, h, bg.r, bg.g, bg.b, bg.a);
                float bw = parseFloat(m.prop("borderWidth"), 0f);
                if (bw > 0f) {
                    ColorValue bc = ColorValue.parse(m.prop("border"), Theme.BORDER);
                    p.withBorder(bw * s, bc.r, bc.g, bc.b, bc.a);
                }
                // canvas children: constructed with panel-relative coordinates
                for (WidgetModel c : m.children) {
                    if (!c.visible) continue;
                    p.addChild(create(c, -m.x * s, -m.y * s, s, boundsMap));
                }
                result = p;
                break;
            }
            case "window": {
                ColorValue bg = ColorValue.parse(m.prop("bg"), Theme.PANEL);
                Window win = new Window(x, y, w, h, m.prop("title"),
                        bg.r, bg.g, bg.b, bg.a);
                win.withCloseButton(Boolean.parseBoolean(m.prop("closable")));
                float wbw = parseFloat(m.prop("borderWidth"), 0f);
                if (wbw > 0f) {
                    ColorValue bc = ColorValue.parse(m.prop("border"), Theme.BORDER);
                    win.withBorder(wbw * s, bc.r, bc.g, bc.b, bc.a);
                }
                for (WidgetModel c : m.children) {
                    if (!c.visible) continue;
                    win.addChild(create(c, -m.x * s, -m.y * s, s, boundsMap));
                }
                result = win;
                break;
            }
            case "textfield": {
                TextField t = new TextField(x, y, w, h, m.prop("placeholder"));
                t.maxLength((int) parseFloat(m.prop("maxLength"), 64f));
                if (!m.prop("text").isEmpty()) t.setText(m.prop("text"));
                result = t;
                break;
            }
            case "image": {
                String src = m.prop("src");
                // cache textures: widgets are rebuilt every frame, decoding
                // per frame is wasteful and re-reads the engine jar constantly
                Long failAt = FAILED_IMAGES.get(src);
                if (failAt == null || System.currentTimeMillis() - failAt > 3000) {
                    try {
                        result = new Image(x, y, w, h,
                                IMAGE_TEXTURES.computeIfAbsent(src, net.openvoxel.engine.rendering.Texture::new));
                        FAILED_IMAGES.remove(src);
                        break;
                    } catch (RuntimeException e) {
                        FAILED_IMAGES.put(src, System.currentTimeMillis());
                    }
                }
                // missing texture: visible placeholder instead of a crash
                result = new Panel(x, y, w, h, 0.4f, 0.12f, 0.12f, 0.85f);
                break;
            }
            case "checkbox":
                result = new Checkbox(x, y, w, h, m.prop("text"),
                        Boolean.parseBoolean(m.prop("checked")), v -> {});
                break;
            case "slider":
                result = new Slider(x, y, w, h,
                        parseFloat(m.prop("min"), 0f), parseFloat(m.prop("max"), 100f),
                        parseFloat(m.prop("value"), 50f), v -> {});
                break;
            case "vbox":
                result = buildBox(m, s, boundsMap, new VBox(x, y, w, h) {
                    @Override protected void renderWidget() {
                        ghostBorder(x, y, width, height);
                        super.renderWidget();
                    }
                });
                break;
            case "hbox":
                result = buildBox(m, s, boundsMap, new HBox(x, y, w, h) {
                    @Override protected void renderWidget() {
                        ghostBorder(x, y, width, height);
                        super.renderWidget();
                    }
                });
                break;
            case "spacer":
                result = new Spacer(x, y, w, h) {
                    @Override protected void renderWidget() {
                        // designer-only ghost: hatched presence, invisible in game
                        GLUIRenderer.drawPanel(x, y, width, height, 0.55f, 0.55f, 0.6f, 0.12f);
                        GLUIRenderer.drawBorder(x, y, width, height, 1f, 0.55f, 0.55f, 0.6f, 0.35f);
                    }
                };
                break;
            case "scrollbox": {
                net.openvoxel.engine.ui.widgets.ScrollBox sb =
                        new net.openvoxel.engine.ui.widgets.ScrollBox(x, y, w, h) {
                    @Override protected void renderWidget() {
                        ghostBorder(x, y, width, height);
                        super.renderWidget();
                    }
                };
                sb.spacing(parseFloat(m.prop("spacing"), 0f) * s);
                sb.barWidth(parseFloat(m.prop("barWidth"), 6f) * s);
                sb.barMinThumb(parseFloat(m.prop("thumbMin"), 16f) * s);
                ColorValue barC = ColorValue.parse(propOr(m, "barColor", "BORDER@0.4"), Theme.BORDER);
                sb.barColor(barC.r, barC.g, barC.b, barC.a);
                ColorValue thumbC = ColorValue.parse(propOr(m, "thumbColor", "HOVER@0.9"), Theme.HOVER);
                sb.thumbColor(thumbC.r, thumbC.g, thumbC.b, thumbC.a);
                // children stack vertically (own heights); no slot data
                for (WidgetModel c : m.children) {
                    if (!c.visible) continue;
                    sb.addChild(create(c, 0, 0, s, boundsMap));
                }
                result = sb;
                break;
            }
            case "invgrid": {
                int count = (int) parseFloat(m.prop("count"), 10f);
                net.openvoxel.engine.ui.widgets.InventoryGrid g =
                        new net.openvoxel.engine.ui.widgets.InventoryGrid(x, y, w, h, count);
                g.direction(m.prop("direction"));
                g.slotSize(parseFloat(m.prop("slotSize"), 30f) * s);
                g.spacing(parseFloat(m.prop("spacing"), 4f) * s);
                g.slotBase(m.prop("slotBase"), (int) parseFloat(m.prop("slotStart"), 0f));
                result = g;
                break;
            }
            case "pingbars": {
                net.openvoxel.engine.ui.widgets.PingBars p =
                        new net.openvoxel.engine.ui.widgets.PingBars(x, y);
                p.level((int) parseFloat(m.prop("level"), 5f));
                ColorValue c = ColorValue.parse(m.prop("color"), Theme.GREEN);
                p.color(c.r, c.g, c.b);
                result = p;
                break;
            }
            case "itemslot": {
                net.openvoxel.engine.ui.widgets.ItemSlot slot =
                        new net.openvoxel.engine.ui.widgets.ItemSlot(x, y, w, h, s2 -> {});
                net.openvoxel.engine.world.block.Block bt = resolveBlock(m.prop("item"));
                int count = (int) parseFloat(m.prop("count"), 0f);
                if (bt != null && count <= 0) count = 1;
                if (bt != null) slot.item(bt, count);
                result = slot;
                break;
            }
            case "playerpreview": {
                net.openvoxel.engine.ui.widgets.PlayerPreview pp =
                        new net.openvoxel.engine.ui.widgets.PlayerPreview(x, y, w, h);
                pp.pose(m.prop("pose").isEmpty() ? "idle" : m.prop("pose"));
                pp.spin(Boolean.parseBoolean(m.prop("spin")));
                if (!m.prop("yaw").isEmpty()) pp.yaw(parseFloat(m.prop("yaw"), 180f));
                pp.zoom(parseFloat(m.prop("zoom"), 1f));
                if (!m.prop("skin").isEmpty()) pp.skin(m.prop("skin"));
                if (!m.prop("model").isEmpty()) pp.model(m.prop("model"));
                result = pp;
                break;
            }
            default:
                result = new Panel(x, y, w, h, 1f, 0f, 1f, 0.4f); // unknown: magenta marker
                break;
        }
        // labels size to their text by default; the model's box is
        // authoritative so align anchors where the user drew it
        if (result instanceof Label
                && !Boolean.parseBoolean(m.prop("center"))
                && m.width > 0 && m.height > 0) {
            result.setBounds(result.getX(), result.getY(), m.width * s, m.height * s);
        }
        if (boundsMap != null) boundsMap.put(m, result);
        return result;
    }

    /** Fills a container with its children (recursively) and applies slots. */
    private static Container buildBox(WidgetModel m, float s,
                                      Map<WidgetModel, Widget> boundsMap, Container box) {
        for (WidgetModel c : m.children) {
            if (!c.visible) continue;
            // child coordinates are placeholders; arrange() sets real bounds
            Widget cw = create(c, 0, 0, s, boundsMap);
            box.addChild(cw, c.slotWeight);
            Container.Slot slot = box.slot(cw);
            slot.padding(c.slotPad * s);
            slot.align(alignCode(c.slotHAlign), alignCode(c.slotVAlign));
        }
        return box;
    }

    private static void ghostBorder(float x, float y, float w, float h) {
        GLUIRenderer.drawBorder(x, y, w, h, 1f, 0.35f, 0.55f, 0.9f, 0.45f);
    }

    static int alignCode(String a) {
        switch (a) {
            case "start": return 1;
            case "center": return 2;
            case "end": return 3;
            default: return 0;
        }
    }

    static float parseFloat(String s, float fallback) {
        try { return Float.parseFloat(s.trim()); } catch (Exception e) { return fallback; }
    }

    /** Prop value, or the default when the key is absent/blank (older projects). */
    private static String propOr(WidgetModel m, String key, String dflt) {
        String v = m.prop(key).trim();
        return v.isEmpty() ? dflt : v;
    }

    /** Block name (any case) or numeric id -> Block; null when unknown. */
    static net.openvoxel.engine.world.block.Block resolveBlock(String name) {
        if (name == null || name.trim().isEmpty()) return null;
        String n = name.trim();
        net.openvoxel.engine.world.block.Block b =
                net.openvoxel.engine.world.block.BlockRegistry.byName(n);
        if (b != null) return b;
        try {
            return net.openvoxel.engine.world.block.BlockRegistry.byId(Integer.parseInt(n));
        } catch (Exception e) {
            return null;
        }
    }
}
