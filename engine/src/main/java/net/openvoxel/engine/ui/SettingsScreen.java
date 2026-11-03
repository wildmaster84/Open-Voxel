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

/**
 * In-game settings: render distance (server-capped), volume, renderer
 * backend, and keybinds. Everything persists through Settings immediately
 * on change — there is no separate "apply" step except the renderer
 * backend, which is read at boot.
 *
 * Layout is owned by the UI Builder project "Settings"
 * (builder/ui-projects/Settings) — rearrange there, re-export, and re-wire
 * the actions marked below.
 */
public class SettingsScreen extends Screen {

    private static final Map<String, String> BIND_NAMES = new LinkedHashMap<>();
    static {
        BIND_NAMES.put("pause", "Pause");
        BIND_NAMES.put("inventory", "Inventory");
        BIND_NAMES.put("inventoryMenu", "Inventory Menu");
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
    /** Action currently waiting for the user to press its new key. */
    private String capturing = null;

    public SettingsScreen(Camera camera, int windowWidth, int windowHeight) {
        super(camera);
    }

    @Override
    protected void build(float w, float h) {
        Settings s = Settings.get();
        ScaleBox root = add(new ScaleBox(0, 0, w, h, 854, 480));
        Panel panel = root.addChild(new Panel(177, 30, 500, 420,
                Theme.PANEL[0], Theme.PANEL[1], Theme.PANEL[2], Theme.PANEL[3])
                .withBorder(2, Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]));
        VBox box = panel.addChild(new VBox(20, 14, 460, 380));

        // --- title ---
        Label label1 = box.addChild(new Label(0, 0, "Settings").textScale(1.4f).align(Label.ALIGN_CENTER), 0);
		box.slot(label1).align(2, 2).padding(15);
        box.addChild(new Spacer(0, 0, 10, 8), 0);

        // --- video ---
        box.addChild(new Label(0, 0, "Video")
                .color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3])
                .textScale(1.1f), 0);
        box.addChild(new Spacer(0, 0, 10, 4), 0);

        HBox rdRow = box.addChild(new HBox(0, 0, 460, 24), 0);
        rdLabel = rdRow.addChild(new Label(0, 0, ""), 1);
        rdRow.addChild(new Slider(0, 0, 260, 20, 2, 16, s.renderDistance, v -> {
            s.renderDistance = Math.round(v);
            updateLabels();
            VoxelEngine.getEngine().applyRenderDistance();
            s.save();
        }), 0);

        box.addChild(new Spacer(0, 0, 10, 2), 0);

        HBox rendererRow = box.addChild(new HBox(0, 0, 460, 26), 0);
        rendererRow.addChild(new Label(0, 0, ""), 1);
        rendererButton = rendererRow.addChild(new Button(0, 0, 260, 24, "OpenGL", btn -> {
            s.renderer = s.renderer.equals("opengl") ? "vulkan" : "opengl";
            updateLabels();
            s.save();
        }).textScale(0.8f), 0);

        box.addChild(new Spacer(0, 0, 10, 2), 0);

        HBox vsyncRow = box.addChild(new HBox(0, 0, 460, 26), 0);
        vsyncRow.addChild(new Label(0, 0, ""), 1);
        vsyncRow.addChild(new Checkbox(0, 0, 24, 24, "", s.vsync, on -> {
            s.vsync = on;
            VoxelEngine eng = VoxelEngine.getEngine();
            if (eng != null) eng.setVsync(on);
            s.save();
        }), 0);

        box.addChild(new Spacer(0, 0, 10, 10), 0);

        // --- audio ---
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

        // --- controls ---
        box.addChild(new Label(0, 0, "Controls")
                .color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3])
                .textScale(1.1f), 0);
        box.addChild(new Spacer(0, 0, 10, 4), 0);

        String[][] bindRows = {
                {"pause", "inventory"},
                {"inventoryMenu", "chat"},
                {"debug", "profiler"},
                {"respawn", "perspective"},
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

        // --- done (pinned to the bottom) ---
        box.addChild(new Spacer(0, 0, 10, 1), 1);
        HBox doneRow = box.addChild(new HBox(0, 0, 460, 28), 0);
        doneRow.addChild(new Spacer(0, 0, 155, 28), 1);
        doneRow.addChild(new Button(0, 0, 150, 26, "Done", btn -> {
            Settings.get().save();
            close();
        }), 0);
        doneRow.addChild(new Spacer(0, 0, 155, 28), 1);
        
        Label label7 = panel.addChild(new Label(27, 166, "VSync"));
		label7.setBounds(27, 166, 120, 18);
		Label label8 = panel.addChild(new Label(27, 138, "Renderer"));
		label8.setBounds(27, 138, 120, 18);

        updateLabels();
    }

    private Button bindButton(String action) {
        Button b = new Button(0, 0, 226, 24, BIND_NAMES.get(action), btn -> startCapture(action))
                .textScale(0.8f);
        bindButtons.put(action, b);
        return b;
    }

    private void startCapture(String action) {
        if (capturing != null) {
            // already capturing another bind — cancel it first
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
        // capitalize words: "left shift" -> "Left Shift"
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
        if (key == 256) { // Esc cancels the capture, never binds itself here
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
