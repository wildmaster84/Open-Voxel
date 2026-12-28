package net.openvoxel.builder;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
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

        float pw = 380f;
        float rowH = 28f;
        float ph = BuilderUi.HEADER_H + 10f + projects.size() * rowH + 52f;
        float px = (w - pw) / 2f, py = (h - ph) / 2f;

        // card + header (painted by a chrome widget under the rows)
        add(BuilderUi.painter(px, py, pw, ph, () -> {
            BuilderUi.card(px, py, pw, ph);
            BuilderUi.cardHeader(px, py, pw, "OPEN PROJECT", projects.size() + " saved");
            BuilderUi.dividerH(px + 12f, py + ph - 46f, pw - 24f);
        }));

        float ry = py + BuilderUi.HEADER_H + 10f;
        for (int i = 0; i < projects.size(); i++) {
            String name = projects.get(i);
            add(new UiButton(px + 8f, ry, pw - 16f, rowH, name, UiButton.FLAT, () -> {
                close();
                onPick.accept(name);
            }).left(14f));
            ry += rowH;
        }

        add(new UiButton(px + pw - 104f, py + ph - 38f, 92f, 28f, "Cancel", UiButton.FLAT, this::close));
    }
}
