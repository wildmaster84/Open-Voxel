package net.openvoxel.client;

import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.UIManager;
import net.openvoxel.engine.ui.widgets.Button;
import net.openvoxel.engine.ui.widgets.Label;
import net.openvoxel.engine.ui.widgets.MenuBackdrop;
import net.openvoxel.engine.ui.widgets.Screen;
import net.openvoxel.engine.ui.widgets.TextField;
import org.lwjgl.glfw.GLFW;

/**
 * World options for an existing save: rename (display name only — the
 * folder never moves, MC-style) and switch the game mode, which the
 * integrated server reads on the next join. Seed and creation date are
 * fixed properties of the save, so they're shown read-only.
 */
public class WorldOptionsScreen extends Screen {
    private final WorldSaves.Entry entry;
    private int gameMode;

    public WorldOptionsScreen(int width, int height, WorldSaves.Entry entry) {
        super(width, height);
        this.entry = entry;
        this.gameMode = entry.gameMode;
    }

    @Override
    protected void build(float w, float h) {
        float cx = w / 2f;
        add(new MenuBackdrop(0, 0, w, h));

        add(new Label(cx - 140, 60, "World Options")
                .color(Theme.GREEN[0], Theme.GREEN[1], Theme.GREEN[2], Theme.GREEN[3]));

        TextField nameField = add(new TextField(cx - 200, 130, 400, 34, "World name"));
        nameField.setText(entry.name);
        nameField.maxLength(48);

        add(new Button(cx - 200, 180, 400, 30, "Game Mode: " + modeName(), b -> {
            gameMode = gameMode == Protocol.MODE_CREATIVE
                    ? Protocol.MODE_SURVIVAL : Protocol.MODE_CREATIVE;
            b.setText("Game Mode: " + modeName());
        }));

        add(new Label(cx - 200, 226, "Seed: " + entry.seed)
                .color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]));

        add(new Button(cx - 200, 260, 190, 36, "Save", b -> {
            String name = nameField.getText().trim();
            entry.name = name.isEmpty() ? entry.name : name;
            entry.gameMode = gameMode;
            WorldSaves.save(entry);
            back();
        }));

        add(new Button(cx + 10, 260, 190, 36, "Cancel", b -> back()));
    }

    private String modeName() {
        return gameMode == Protocol.MODE_SURVIVAL ? "Survival" : "Creative";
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
