package net.openvoxel.client;

import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.UIManager;
import net.openvoxel.engine.ui.widgets.Button;
import net.openvoxel.engine.ui.widgets.Label;
import net.openvoxel.engine.ui.widgets.MenuBackdrop;
import net.openvoxel.engine.ui.widgets.Screen;
import net.openvoxel.engine.ui.widgets.TextField;
import org.lwjgl.glfw.GLFW;

import java.util.Random;

/** New-world form: name, seed (blank = random), seed preset buttons. */
public class CreateWorldScreen extends Screen {
    private int gameMode = net.openvoxel.engine.net.Protocol.MODE_CREATIVE;

    public CreateWorldScreen(int width, int height) {
        super(width, height);
    }

    @Override
    protected void build(float w, float h) {
        float cx = w / 2f;
        add(new MenuBackdrop(0, 0, w, h));

        add(new Label(cx - 140, 60, "Create World")
                .color(Theme.GREEN[0], Theme.GREEN[1], Theme.GREEN[2], Theme.GREEN[3]));

        TextField nameField = add(new TextField(cx - 200, 130, 400, 34, "World name"));
        nameField.setText("New World");
        nameField.maxLength(48);

        TextField seedField = add(new TextField(cx - 200, 180, 400, 34, "Seed (blank = random)"));
        seedField.maxLength(32);

        // ---- seed presets ----
        add(new Label(cx - 200, 228, "Presets:")
                .color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]));
        add(new Button(cx - 200, 244, 126, 30, "Random", b ->
                seedField.setText(Long.toString(new Random().nextLong()))));
        add(new Button(cx - 64, 244, 126, 30, "Classic", b ->
                seedField.setText("2025")));
        add(new Button(cx + 72, 244, 126, 30, "Zero", b ->
                seedField.setText("0")));

        // ---- game mode toggle ----
        add(new Button(cx - 200, 278, 400, 30, "Game Mode: Creative", b -> {
            gameMode = gameMode == net.openvoxel.engine.net.Protocol.MODE_CREATIVE
                    ? net.openvoxel.engine.net.Protocol.MODE_SURVIVAL
                    : net.openvoxel.engine.net.Protocol.MODE_CREATIVE;
            b.setText("Game Mode: " + (gameMode == net.openvoxel.engine.net.Protocol.MODE_SURVIVAL
                    ? "Survival" : "Creative"));
        }));

        add(new Button(cx - 200, 310, 190, 36, "Create", b -> {
            WorldSaves.Entry e = WorldSaves.create(nameField.getText(),
                    WorldSaves.parseSeed(seedField.getText()), gameMode);
            ClientMain.startSingleplayer(e);
        }));

        add(new Button(cx + 10, 310, 190, 36, "Cancel", b -> back()));
    }

    private void back() {
        UIManager.get().closeAllGUIs();
        UIManager.get().openGUI(new SingleplayerScreen(windowWidth, windowHeight));
    }

    @Override
    public void onKeyPress(int key) {
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            back();
            return;
        }
        super.onKeyPress(key);
    }
}
