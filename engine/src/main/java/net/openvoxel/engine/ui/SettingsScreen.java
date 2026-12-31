package net.openvoxel.engine.ui;

import java.util.LinkedHashMap;
import java.util.Map;

import net.openvoxel.engine.Settings;
import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.input.Key;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.ui.widgets.Button;
import net.openvoxel.engine.ui.widgets.Checkbox;
import net.openvoxel.engine.ui.widgets.HBox;
import net.openvoxel.engine.ui.widgets.Label;
import net.openvoxel.engine.ui.widgets.Panel;
import net.openvoxel.engine.ui.widgets.ScaleBox;
import net.openvoxel.engine.ui.widgets.Screen;
import net.openvoxel.engine.ui.widgets.Slider;
import net.openvoxel.engine.ui.widgets.Spacer;
import net.openvoxel.engine.ui.widgets.VBox;

public class SettingsScreen extends Screen {

    private static final Map<String, String> BIND_NAMES = new LinkedHashMap<>();
    static {
        BIND_NAMES.put("pause", "Pause");
        BIND_NAMES.put("inventory", "Inventory");
        BIND_NAMES.put("inventoryMenu", "Inventory Menu");
        BIND_NAMES.put("crafting", "Crafting");
        BIND_NAMES.put("chat", "Chat");
        BIND_NAMES.put("debug", "Debug Overlay");
        BIND_NAMES.put("profiler", "Profiler");
        BIND_NAMES.put("respawn", "Respawn");
        BIND_NAMES.put("perspective", "Perspective");
    }

    private Label rdLabel;
    private Label volLabel;
    private Button rendererButton;
    private final Map<String, Button> bindButtons = new LinkedHashMap<>();
    private String capturing = null;

    public SettingsScreen(Camera camera, int windowWidth, int windowHeight) {
        super(camera);
    }

    @Override
    protected void build(float w, float h) {
        Settings s = Settings.get();
        ScaleBox root = add(new ScaleBox(0, 0, w, h, 854, 480));
        Panel panel = root.addChild(new Panel(27, 20, 800, 440,
                Theme.PANEL[0], Theme.PANEL[1], Theme.PANEL[2], Theme.PANEL[3])
                .withBorder(2, Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]));
        VBox box = panel.addChild(new VBox(20, 14, 460, 410));

        Label label1 = box.addChild(new Label(0, 0, "Settings").textScale(1.4f).align(Label.ALIGN_CENTER), 0);
		box.slot(label1).align(2, 2).padding(15);
        box.addChild(new Spacer(0, 0, 10, 8), 0);

        box.addChild(new Label(0, 0, "Video")
                .color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3])
                .textScale(1.1f), 0);
        box.addChild(new Spacer(0, 0, 10, 4), 0);

        HBox rdRow = box.addChild(new HBox(0, 0, 460, 24), 0);
        rdLabel = rdRow.addChild(new Label(0, 0, ""), 1);
        rdRow.addChild(new Slider(0, 0, 260, 20, 2, 64, s.renderDistance, v -> {
            s.renderDistance = Math.round(v);
            updateLabels();
            VoxelEngine.getEngine().applyRenderDistance();
            s.save();
        }), 0);

        box.addChild(new Spacer(0, 0, 10, 2), 0);

        HBox rendererRow = box.addChild(new HBox(0, 0, 460, 26), 0);
        rendererRow.addChild(new Label(0, 0, "Renderer"), 1);
        rendererButton = rendererRow.addChild(new Button(0, 0, 260, 24, "OpenGL", btn -> {
            s.renderer = s.renderer.equals("opengl") ? "vulkan" : "opengl";
            updateLabels();
            s.save();
        }).textScale(0.8f), 0);

        box.addChild(new Spacer(0, 0, 10, 2), 0);

        HBox vsyncRow = box.addChild(new HBox(0, 0, 460, 26), 0);
        vsyncRow.addChild(new Label(0, 0, "VSync"), 1);
        vsyncRow.addChild(new Checkbox(0, 0, 24, 24, "", s.vsync, on -> {
            s.vsync = on;
            VoxelEngine eng = VoxelEngine.getEngine();
            if (eng != null) eng.setVsync(on);
            s.save();
        }), 0);

        box.addChild(new Spacer(0, 0, 10, 10), 0);

        box.addChild(new Label(0, 0, "Audio")
                .color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3])
                .textScale(1.1f), 0);
        box.addChild(new Spacer(0, 0, 10, 4), 0);

        HBox volRow = box.addChild(new HBox(0, 0, 460, 24), 0);
        volLabel = volRow.addChild(new Label(0, 0, "Volume"), 1);
        volRow.addChild(new Slider(0, 0, 260, 20, 0, 100, s.volume, v -> {
            s.volume = Math.round(v);
            updateLabels();
            s.save();
        }), 0);

        box.addChild(new Spacer(0, 0, 10, 10), 0);

        box.addChild(new Label(0, 0, "Controls")
                .color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3])
                .textScale(1.1f), 0);
        box.addChild(new Spacer(0, 0, 10, 4), 0);

        String[][] bindRows = {
                {"pause", "inventory"},
                {"inventoryMenu", "chat"},
                {"crafting", "debug"},
                {"profiler", "respawn"},
                {"perspective", null},
        };
        for (String[] row : bindRows) {
            HBox kbRow = box.addChild(new HBox(0, 0, 460, 24), 0);
            kbRow.addChild(bindButton(row[0]), 1);
            kbRow.addChild(new Spacer(0, 0, 8, 24), 0);
            if (row[1] != null) {
                kbRow.addChild(bindButton(row[1]), 1);
            } else {
                kbRow.addChild(new Spacer(0, 0, 226, 24), 1);
            }
            box.addChild(new Spacer(0, 0, 10, 4), 0);
        }

        box.addChild(new Spacer(0, 0, 10, 1), 1);
        HBox doneRow = box.addChild(new HBox(0, 0, 460, 28), 0);
        doneRow.addChild(new Spacer(0, 0, 155, 28), 1);
        doneRow.addChild(new Button(0, 0, 150, 26, "Done", btn -> {
            Settings.get().save();
            close();
        }), 0);
        doneRow.addChild(new Spacer(0, 0, 155, 28), 1);
        
        VBox graphics = panel.addChild(new VBox(510, 20, 270, 390));
        graphics.addChild(new Label(0, 0, "World graphics").textScale(1.2f), 0);
        graphics.addChild(new Spacer(0, 0, 10, 15), 0);
        graphics.addChild(new Checkbox(0, 0, 260, 24, "Atmospheric fog", s.atmosphericFog, on -> {
            s.atmosphericFog = on; s.save();
        }), 0);
        graphics.addChild(new Spacer(0, 0, 10, 8), 0);
        graphics.addChild(new Checkbox(0, 0, 260, 24, "Directional lighting", s.directionalLighting, on -> {
            s.directionalLighting = on; s.save();
        }), 0);
        graphics.addChild(new Spacer(0, 0, 10, 8), 0);
        graphics.addChild(new Checkbox(0, 0, 260, 24, "Water effects", s.waterEffects, on -> {
            s.waterEffects = on; s.save();
        }), 0);
        graphics.addChild(new Spacer(0, 0, 10, 15), 0);
        graphics.addChild(new Label(0, 0, "Sun shadows"), 0);
        graphics.addChild(new Button(0, 0, 260, 26, shadowText(s), btn -> {
            s.sunShadows = (s.sunShadows + 1) % 4;
            btn.setText(shadowText(s)); s.save();
        }).textScale(0.8f), 0);
        graphics.addChild(new Spacer(0, 0, 10, 10), 0);
        graphics.addChild(new Label(0, 0, "MSAA (restart)"), 0);
        graphics.addChild(new Button(0, 0, 260, 26, aaText(s), btn -> {
            s.antiAliasingSamples = s.antiAliasingSamples == 0 ? 2 :
                    s.antiAliasingSamples == 2 ? 4 : s.antiAliasingSamples == 4 ? 8 : 0;
            btn.setText(aaText(s)); s.save();
        }).textScale(0.8f), 0);
        graphics.addChild(new Spacer(0, 0, 10, 12), 0);
        graphics.addChild(new Label(0, 0, "Shadows and MSAA affect FPS.").textScale(0.75f), 0);
        graphics.addChild(new Label(0, 0, "Turn off for maximum speed.").textScale(0.75f), 0);

        updateLabels();
    }

    private static String shadowText(Settings s) {
        return new String[]{"Off", "Low / 48 blocks", "Medium / 72 blocks", "High / 96 blocks"}[s.sunShadows];
    }
    private static String aaText(Settings s) {
        return s.antiAliasingSamples == 0 ? "Off" : s.antiAliasingSamples + "x MSAA";
    }

    private Button bindButton(String action) {
        Button b = new Button(0, 0, 226, 24, BIND_NAMES.get(action), btn -> startCapture(action))
                .textScale(0.8f);
        bindButtons.put(action, b);
        return b;
    }

    private void startCapture(String action) {
        if (capturing != null) {
            bindButtons.get(capturing).setText(bindText(capturing));
        }
        capturing = action;
        bindButtons.get(action).setText(BIND_NAMES.get(action) + ": press a key (Esc cancels)");
    }

    private void updateLabels() {
        Settings s = Settings.get();
        VoxelEngine eng = VoxelEngine.getEngine();
        String cap = (eng == null || eng.getServerViewDistanceCap() == Integer.MAX_VALUE)
                ? "" : " (server max " + eng.getServerViewDistanceCap() + ")";
        rdLabel.setText("Render Distance: " + s.renderDistance + cap);
        volLabel.setText("Volume: " + s.volume + "%");
        rendererButton.setText("Renderer: "
                + (s.renderer.equals("vulkan")
                        ? "Vulkan (applies on restart)"
                        : "OpenGL"));
        for (Map.Entry<String, Button> e : bindButtons.entrySet()) {
            if (!e.getKey().equals(capturing)) e.getValue().setText(bindText(e.getKey()));
        }
    }

    private String bindText(String action) {
        int code = Settings.get().bind(action);
        Key k = Key.fromCode(code);
        String name = (k == Key.UNKNOWN)
                ? ("#" + code)
                : k.name().replace('_', ' ').toLowerCase();
        String[] parts = name.split(" ");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
        }
        return BIND_NAMES.get(action) + ": " + sb;
    }

    @Override
    public void onKeyPress(int key) {
        if (capturing == null) return;
        if (key == 256) {
            bindButtons.get(capturing).setText(bindText(capturing));
            capturing = null;
            return;
        }
        Settings.get().binds.put(capturing, key);
        Settings.get().save();
        bindButtons.get(capturing).setText(bindText(capturing));
        capturing = null;
    }

    @Override
    public void onClose() {
        Settings.get().save();
    }
}
