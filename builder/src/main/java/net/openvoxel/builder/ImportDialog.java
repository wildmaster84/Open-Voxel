package net.openvoxel.builder;

import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.widgets.Label;
import net.openvoxel.engine.ui.widgets.Panel;
import net.openvoxel.engine.ui.widgets.Screen;
import net.openvoxel.engine.ui.widgets.TextField;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.function.Consumer;

/** Stacked modal: paste the path of an exported Screen .java file, import it
 *  back into a project (see {@link JavaImporter}). */
public class ImportDialog extends Screen {

    private final Consumer<JavaImporter.Result> onImport;
    private TextField pathField;
    private Label errorLabel;

    public ImportDialog(int width, int height, Consumer<JavaImporter.Result> onImport) {
        super(width, height);
        this.onImport = onImport;
    }

    @Override
    protected void build(float w, float h) {
        add(new Panel(0, 0, w, h, Theme.OVERLAY[0], Theme.OVERLAY[1], Theme.OVERLAY[2], Theme.OVERLAY[3]));

        float pw = 660f, ph = 200f;
        float px = (w - pw) / 2f, py = (h - ph) / 2f;

        add(BuilderUi.painter(px, py, pw, ph, () -> {
            BuilderUi.card(px, py, pw, ph);
            BuilderUi.cardHeader(px, py, pw, "IMPORT JAVA SCREEN");
            BuilderUi.text("Path to an exported *Screen.java (absolute or relative to the builder):",
                    px + 16f, py + BuilderUi.HEADER_H + 8f, 20f, 0.9f, BuilderUi.DIM);
            BuilderUi.dividerH(px + 12f, py + ph - 46f, pw - 24f);
        }));

        pathField = add(new TextField(px + 16f, py + BuilderUi.HEADER_H + 34f, pw - 32f, 28f,
                "../client/src/main/java/net/openvoxel/client/MainMenuScreen.java"));
        pathField.maxLength(512);

        errorLabel = add(new Label(px + 16f, py + BuilderUi.HEADER_H + 84f, ""));
        errorLabel.color(Theme.RED[0], Theme.RED[1], Theme.RED[2], Theme.RED[3]);

        add(new UiButton(px + pw - 200f, py + ph - 38f, 92f, 28f, "Import", UiButton.PRIMARY, this::doImport));
        add(new UiButton(px + pw - 104f, py + ph - 38f, 92f, 28f, "Cancel", UiButton.FLAT, this::close));
    }

    private void doImport() {
        String raw = pathField.getText().trim();
        if (raw.isEmpty()) {
            errorLabel.setText("enter a path first");
            return;
        }
        Path file = Paths.get(raw);
        if (!Files.isRegularFile(file)) {
            errorLabel.setText("not found: " + file.toAbsolutePath());
            return;
        }
        try {
            JavaImporter.Result r = JavaImporter.importFile(file);
            close();
            onImport.accept(r);
        } catch (Exception e) {
            errorLabel.setText("import failed: " + e.getMessage());
        }
    }

    @Override
    public void onKeyPress(int key) {
        // Enter imports; everything else goes to the focused field
        if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER) {
            doImport();
            return;
        }
        super.onKeyPress(key);
    }
}
