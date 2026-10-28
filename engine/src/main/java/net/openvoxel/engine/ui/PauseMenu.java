package net.openvoxel.engine.ui;


import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.ui.widgets.*;

/**
 * Pause menu built on the widget toolkit. The whole menu is declarative —
 * compare with the old hand-computed layout + duplicated hit-testing.
 */
public class PauseMenu extends Screen {

    public PauseMenu(Camera camera, int windowWidth, int windowHeight) {
        super(camera);
    }

    @Override
	protected void build(float w, float h) {
		ScaleBox root = add(new ScaleBox(0, 0, w, h, 854, 480));
		// panel1
		Panel panel1 = root.addChild(new Panel(311, 116, 232, 248, Theme.PANEL[0], Theme.PANEL[1], Theme.PANEL[2], Theme.PANEL[3]).withBorder(2, Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]));
		Image image1 = panel1.addChild(new Image(40, 4, 152, 63.65f, "textures/logo.png"));
		VBox vbox1 = panel1.addChild(new VBox(32, 76, 168, 156));
		Button button1 = vbox1.addChild(new Button(0, 0, 150, 26, "Resume", btn -> {
			close();
		}).textScale(0.8f), 0);
		Spacer spacer1 = vbox1.addChild(new Spacer(0, 0, 40, 40), 1);
		vbox1.slot(spacer1).padding(5);
		Button settingsButton = vbox1.addChild(new Button(0, 0, 200, 26, "Settings", btn -> {
			net.openvoxel.engine.ui.UIManager.get().openGUI(
					new SettingsScreen(camera, 0, 0));
		}).textScale(0.8f), 0);
		Spacer spacerSettings = vbox1.addChild(new Spacer(0, 0, 20, 20), 1);
		vbox1.slot(spacerSettings).padding(5);
		Button button2 = vbox1.addChild(new Button(0, 0, 200, 26, "Main Menu", btn -> {
			Runnable handler = VoxelEngine.getEngine().getExitToMenuHandler();
            if (handler != null) {
                handler.run();
            } else {
                // Standalone engine (no game layer): quitting is the only exit.
                VoxelEngine.getEngine().cleanup();
                System.exit(0);
            }
		}).textScale(0.8f), 0);
		Spacer spacer2 = vbox1.addChild(new Spacer(0, 0, 40, 40), 1);
		vbox1.slot(spacer2).padding(10);
		Button button3 = vbox1.addChild(new Button(0, 0, 200, 26, "Exit", btn -> {
			VoxelEngine.getEngine().stop();
		}).textScale(0.8f), 0);
	}
}
