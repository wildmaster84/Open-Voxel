package net.openvoxel.builder;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Project persistence. Layout under ./ui-projects/:
 *   ui-projects/<name>/<name>.uibuild.json   (design project, builder-only)
 *   ui-projects/<name>/<Name>Screen.java     (exported code, commit this)
 */
public final class ProjectStore {

    private ProjectStore() {}

    public static Path root() {
        return Paths.get("ui-projects");
    }

    public static Path projectDir(String name) {
        return root().resolve(safe(name));
    }

    /**
     * Imports an image from an absolute filesystem path into the project's
     * assets folder ({@code ui-projects/<name>/assets/}) and returns the
     * src the widget should use ({@code assets/<filename>}) so the project
     * is self-contained and the export references a stable relative path.
     * Returns null when {@code path} is not an existing file (nothing to
     * import — the caller treats the value as a normal classpath src).
     */
    public static String importImage(String path, String projectName) throws IOException {
        if (path == null || path.trim().isEmpty()) return null;
        Path src = Paths.get(path.trim());
        if (!src.isAbsolute() || !java.nio.file.Files.isRegularFile(src)) return null;
        Path assetsDir = projectDir(projectName).resolve("assets");
        java.nio.file.Files.createDirectories(assetsDir);
        Path dest = assetsDir.resolve(src.getFileName());
        java.nio.file.Files.copy(src, dest,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        return "assets/" + dest.getFileName();
    }

    public static Path save(ScreenModel model) throws IOException {
        Path dir = projectDir(model.name);
        Files.createDirectories(dir);
        Path file = dir.resolve(safe(model.name) + ".uibuild.json");
        try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            w.write(model.toJson().toString(2));
        }
        return file;
    }

    public static ScreenModel load(String name) throws IOException {
        Path file = projectDir(name).resolve(safe(name) + ".uibuild.json");
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return ScreenModel.fromJson(new JSONObject(new JSONTokener(r)));
        }
    }

    public static Path exportJava(ScreenModel model) throws IOException {
        Path dir = projectDir(model.name);
        Files.createDirectories(dir);
        Path file = dir.resolve(JavaExporter.className(model.name) + ".java");
        Files.write(file, JavaExporter.export(model).getBytes(StandardCharsets.UTF_8));
        return file;
    }

    /** Exports the paste-ready plugin UI class (<Name>Ui.java) that builds
     *  the screen through the server-driven Ui API. */
    public static Path exportPlugin(ScreenModel model) throws IOException {
        Path dir = projectDir(model.name);
        Files.createDirectories(dir);
        Path file = dir.resolve(PluginUiExporter.className(model.name) + ".java");
        Files.write(file, PluginUiExporter.export(model).getBytes(StandardCharsets.UTF_8));
        return file;
    }

    public static List<String> listProjects() {
        List<String> out = new ArrayList<>();
        Path root = root();
        if (!Files.isDirectory(root)) return out;
        try (var stream = Files.list(root)) {
            stream.filter(Files::isDirectory).forEach(d -> {
                String n = d.getFileName().toString();
                if (Files.exists(d.resolve(n + ".uibuild.json"))) out.add(n);
            });
        } catch (IOException ignored) {}
        out.sort(String::compareToIgnoreCase);
        return out;
    }

    private static String safe(String name) {
        String s = name.trim().replaceAll("[^A-Za-z0-9._-]+", "_");
        return s.isEmpty() ? "untitled" : s;
    }
}
