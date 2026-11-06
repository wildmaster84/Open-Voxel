package net.openvoxel.client;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.UIManager;
import net.openvoxel.engine.ui.widgets.Button;
import net.openvoxel.engine.ui.widgets.Label;
import net.openvoxel.engine.ui.widgets.MenuBackdrop;
import net.openvoxel.engine.ui.widgets.Screen;
import net.openvoxel.engine.ui.widgets.Widget;
import org.lwjgl.glfw.GLFW;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/**
 * Singleplayer world browser: saved-world rows (name, seed, last played),
 * single-click select, double-click play, plus Play / Create / Delete / Back.
 */
public class SingleplayerScreen extends Screen {
    private final List<WorldSaves.Entry> worlds;
    private int selected = -1;
    private long lastClickTime = 0;
    private int lastClickIndex = -1;
    private long deleteArmedAt = 0;
    private Button deleteBtn;

    public SingleplayerScreen(int width, int height) {
        super(width, height);
        worlds = WorldSaves.list();
    }

    @Override
    protected void build(float w, float h) {
        float cx = w / 2f;
        add(new MenuBackdrop(0, 0, w, h));

        add(new Label(cx - 140, 40, "Singleplayer")
                .color(Theme.GREEN[0], Theme.GREEN[1], Theme.GREEN[2], Theme.GREEN[3]));

        if (worlds.isEmpty()) {
            String msg = "No worlds yet — create one!";
            add(new Label(cx - GLUIRenderer.getTextWidth(msg) / 2f, h * 0.45f, msg)
                    .color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]));
        }

        // ---- world rows ----
        float rowY = 90;
        float rowH = 56;
        float maxY = h - 150;
        for (int i = 0; i < worlds.size() && rowY + rowH <= maxY; i++) {
            add(new WorldRow(cx - 250, rowY, 500, rowH, i, worlds.get(i), i == selected));
            rowY += rowH + 6;
        }

        // ---- buttons ----
        float btnY = h - 140;
        add(new Button(cx - 250, btnY, 92, 36, "Play", b -> playSelected()));
        add(new Button(cx - 149, btnY, 92, 36, "Edit", b -> editSelected()));
        add(new Button(cx - 48, btnY, 96, 36, "Create New", b -> {
            UIManager.get().closeAllGUIs();
            UIManager.get().openGUI(new CreateWorldScreen(windowWidth, windowHeight));
        }));
        deleteBtn = new Button(cx + 56, btnY, 92, 36, "Delete", b -> deleteClicked());
        deleteBtn.textScale(0.9f);
        add(deleteBtn);
        add(new Button(cx + 158, btnY, 92, 36, "Back", b -> back()));
    }

    private void playSelected() {
        if (selected < 0 || selected >= worlds.size()) return;
        ClientMain.startSingleplayer(worlds.get(selected));
    }

    private void editSelected() {
        if (selected < 0 || selected >= worlds.size()) return;
        UIManager.get().closeAllGUIs();
        UIManager.get().openGUI(new WorldOptionsScreen(windowWidth, windowHeight, worlds.get(selected)));
    }

    private void deleteClicked() {
        if (selected < 0 || selected >= worlds.size()) return;
        long now = System.currentTimeMillis();
        if (now - deleteArmedAt < 4000) {
            WorldSaves.delete(worlds.get(selected));
            worlds.remove(selected);
            selected = -1;
            deleteArmedAt = 0;
            rebuild();
        } else {
            deleteArmedAt = now;
            deleteBtn.setText("Sure?");
        }
    }

    /** Single click = select; double click = play. */
    private void rowClicked(int idx) {
        long now = System.nanoTime() / 1_000_000;
        if (idx == lastClickIndex && now - lastClickTime < 450) {
            selected = idx;
            playSelected();
            return;
        }
        lastClickTime = now;
        lastClickIndex = idx;
        selected = idx;
        deleteArmedAt = 0;
        if (deleteBtn != null) deleteBtn.setText("Delete");
        for (WorldRow r : widgetsOf(WorldRow.class)) {
            r.setSelected(r.index == selected);
        }
    }

    private void back() {
        UIManager.get().closeAllGUIs();
        UIManager.get().openGUI(new MainMenuScreen(windowWidth, windowHeight));
    }

    private void rebuild() {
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

    /** One world row: name (white), seed + last played (gray). */
    private class WorldRow extends Widget {
        private final int index;
        private final WorldSaves.Entry entry;

        WorldRow(float x, float y, float w, float h, int index, WorldSaves.Entry e, boolean selected) {
            super(x, y, w, h);
            this.index = index;
            this.entry = e;
            setSelected(selected);
        }

        @Override
        protected void renderWidget() {
            if (selected) {
                GLUIRenderer.drawPanel(x, y, width, height, Theme.SELECTED[0], Theme.SELECTED[1], Theme.SELECTED[2], 0.95f);
            } else if (hovered) {
                GLUIRenderer.drawPanel(x, y, width, height, Theme.HOVER[0], Theme.HOVER[1], Theme.HOVER[2], 0.95f);
            } else {
                GLUIRenderer.drawPanel(x, y, width, height, Theme.PANEL[0], Theme.PANEL[1], Theme.PANEL[2], 0.9f);
            }
        GLUIRenderer.drawBorder(x, y, width, height, 1f, Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]);

            float fh = GLUIRenderer.getFontHeight();
            float textTop = y + (height - fh * 2f - 2f) / 2f;
            float baseline = textTop + fh * 0.75f;
            GLUIRenderer.drawText(entry.name, x + 10, baseline, Theme.TEXT[0], Theme.TEXT[1], Theme.TEXT[2], Theme.TEXT[3]);

            String sub = "seed " + entry.seed + "  •  "
                    + (entry.gameMode == net.openvoxel.engine.net.Protocol.MODE_SURVIVAL ? "Survival" : "Creative")
                    + "  •  "
                    + new SimpleDateFormat("MMM d, yyyy").format(new Date(entry.lastPlayed));
            GLUIRenderer.drawText(sub, x + 10, baseline + fh + 2f,
                    Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]);
        }

        @Override
        public boolean onClick(float mouseX, float mouseY, int button) {
            rowClicked(index);
            return true;
        }
    }
}
