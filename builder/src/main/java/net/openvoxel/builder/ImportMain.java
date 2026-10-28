package net.openvoxel.builder;

import java.nio.file.Paths;

/** Headless Java import: java net.openvoxel.builder.ImportMain <path-to-Screen.java>
 *  Parses the exported screen back into a project, saves the .uibuild.json,
 *  and re-exports the Java next to it so the round-trip can be diffed. */
public final class ImportMain {
    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.out.println("usage: ImportMain <path-to-Screen.java>");
            return;
        }
        JavaImporter.Result r = JavaImporter.importFile(Paths.get(args[0]));
        for (String w : r.warnings) System.out.println("[warn] " + w);
        System.out.println("saved:   " + ProjectStore.save(r.model).toAbsolutePath());
        System.out.println("re-exported: " + ProjectStore.exportJava(r.model).toAbsolutePath());
    }
}
