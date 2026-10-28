package net.openvoxel.client;

import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.widgets.Label;
import net.openvoxel.engine.ui.widgets.Panel;
import net.openvoxel.engine.ui.widgets.Screen;

/**
 * "Connecting..." overlay shown while the auth POST and the TCP handshake
 * run off the render thread. No controls: the join either succeeds (world
 * entry closes all GUIs) or fails (the error screen replaces this one).
 */
public class ConnectingScreen extends Screen {
    private final String address;

    public ConnectingScreen(int width, int height, String address) {
        super(width, height);
        this.address = address == null ? "" : address;
    }

    @Override
    protected void build(float w, float h) {
        add(new Panel(0, 0, w, h,
                Theme.OVERLAY[0], Theme.OVERLAY[1], Theme.OVERLAY[2], Theme.OVERLAY[3]));
        add(new Label(0, h / 2 - 10, "Connecting to " + address + "...")
                .center(w)
                .color(Theme.TEXT[0], Theme.TEXT[1], Theme.TEXT[2], Theme.TEXT[3]));
        add(new Label(0, h / 2 + 14, "Checking server connectivity")
                .center(w)
                .color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]));
    }
}
