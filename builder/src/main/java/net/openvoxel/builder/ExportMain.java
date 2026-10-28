package net.openvoxel.builder;

/** Headless Java export: java net.openvoxel.builder.ExportMain <projectName>
 *  Writes <project>.java next to the .uibuild.json (same as Export Java).
 *  Pass "plugin" as the second arg for the server-driven Ui class. */
public final class ExportMain {
    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.out.println("usage: ExportMain <projectName> [plugin]");
            for (String p : ProjectStore.listProjects()) System.out.println("  " + p);
            return;
        }
        ScreenModel model = ProjectStore.load(args[0]);
        boolean plugin = args.length > 1 && args[1].equalsIgnoreCase("plugin");
        System.out.println("exported: " + (plugin
                ? ProjectStore.exportPlugin(model).toAbsolutePath()
                : ProjectStore.exportJava(model).toAbsolutePath()));
    }
}
