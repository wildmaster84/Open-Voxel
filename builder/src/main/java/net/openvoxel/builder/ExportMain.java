package net.openvoxel.builder;

/** Headless Java export: java net.openvoxel.builder.ExportMain <projectName>
 *  Writes <project>.java next to the .uibuild.json (same as Export Java). */
public final class ExportMain {
    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.out.println("usage: ExportMain <projectName>");
            for (String p : ProjectStore.listProjects()) System.out.println("  " + p);
            return;
        }
        ScreenModel model = ProjectStore.load(args[0]);
        System.out.println("exported: " + ProjectStore.exportJava(model).toAbsolutePath());
    }
}
