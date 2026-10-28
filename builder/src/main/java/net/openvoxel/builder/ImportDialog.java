package net.openvoxel.builder;

import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.widgets.Button;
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

        float pw = 620, ph = 190;
        float px = (w - pw) / 2f, py = (h - ph) / 2f;
        add(new Panel(px, py, pw, ph, Theme.PANEL[0], Theme.PANEL[1], Theme.PANEL[2], Theme.PANEL[3])
                .withBorder(2f, Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]));
        add(new Label(px + 16, py + 28, "IMPORT JAVA SCREEN"));
        add(new Label(px + 16, py + 52, "Path to an exported *Screen.java (absolute or relative to the builder):"))
                .color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]);

        pathField = add(new TextField(px + 16, py + 62, pw - 32, 28,
                "../client/src/main/java/net/openvoxel/client/MainMenuScreen.java"));
        pathField.maxLength(512);

        errorLabel = add(new Label(px + 16, py + 112, ""));
        errorLabel.color(Theme.RED[0], Theme.RED[1], Theme.RED[2], Theme.RED[3]);

        add(new Button(px + 16, py + ph - 52, 140, 28, "Import", b -> doImport()));
        add(new Button(px + 164, py + ph - 52, 140, 28, "Cancel", b -> close()));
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
