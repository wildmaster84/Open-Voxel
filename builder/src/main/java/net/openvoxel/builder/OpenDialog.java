package net.openvoxel.builder;

import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.widgets.Button;
import net.openvoxel.engine.ui.widgets.Label;
import net.openvoxel.engine.ui.widgets.Panel;
import net.openvoxel.engine.ui.widgets.Screen;

import java.util.List;
import java.util.function.Consumer;

/** Stacked modal listing saved projects; pick one to load it. */
public class OpenDialog extends Screen {

    private final List<String> projects;
    private final Consumer<String> onPick;

    public OpenDialog(int width, int height, List<String> projects, Consumer<String> onPick) {
        super(width, height);
        this.projects = projects;
        this.onPick = onPick;
    }

    @Override
    protected void build(float w, float h) {
        add(new Panel(0, 0, w, h, Theme.OVERLAY[0], Theme.OVERLAY[1], Theme.OVERLAY[2], Theme.OVERLAY[3]));

        float pw = 360;
        float ph = 120 + projects.size() * 36f;
        float px = (w - pw) / 2f, py = (h - ph) / 2f;
        add(new Panel(px, py, pw, ph, Theme.PANEL[0], Theme.PANEL[1], Theme.PANEL[2], Theme.PANEL[3])
                .withBorder(2f, Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]));
        add(new Label(px + 16, py + 28, "OPEN PROJECT"));

        for (int i = 0; i < projects.size(); i++) {
            String name = projects.get(i);
            add(new Button(px + 16, py + 48 + i * 36, pw - 32, 28, name, b -> {
                close();
                onPick.accept(name);
            }));
        }
        add(new Button(px + 16, py + ph - 52, pw - 32, 28, "Cancel", b -> close()));
    }
}
