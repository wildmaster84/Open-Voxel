package net.openvoxel.client;

import net.openvoxel.engine.ui.GLUIRenderer;
import net.openvoxel.engine.ui.Theme;
import net.openvoxel.engine.ui.UIManager;
import net.openvoxel.engine.ui.widgets.Button;
import net.openvoxel.engine.ui.widgets.Label;
import net.openvoxel.engine.ui.widgets.NetworkBackdrop;
import net.openvoxel.engine.ui.widgets.PingBars;
import net.openvoxel.engine.ui.widgets.ScaleBox;
import net.openvoxel.engine.ui.widgets.Screen;
import net.openvoxel.engine.ui.widgets.ScrollBox;
import net.openvoxel.engine.ui.widgets.Panel;
import net.openvoxel.engine.ui.widgets.TextField;
import net.openvoxel.engine.ui.widgets.Widget;
import net.openvoxel.server.GameServer;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * Multiplayer screen from the "server-list" UI builder POC (854x480 design
 * space, ScaleBox-wrapped). Rows are generated from ServerList + ServerPinger
 * into a ScrollBox; single-click selects, double-click joins.
 */
public class ServerSelectScreen extends Screen {
    private static final float DESIGN_W = 854f, DESIGN_H = 480f;

    private final List<ServerList.Entry> servers = new ArrayList<>();
    private final List<ServerPinger.Result> pings = new ArrayList<>();
    private int selected = -1;
    private long lastClickTime = 0;
    private int lastClickIndex = -1;

    public ServerSelectScreen(int width, int height) {
        super(width, height);
        servers.addAll(ServerList.load());
        for (int i = 0; i < servers.size(); i++) {
            pings.add(ServerPinger.ping(servers.get(i).address));
        }
    }

    @Override
    protected void build(float w, float h) {
        add(new NetworkBackdrop(0, 0, w, h));
        ScaleBox root = add(new ScaleBox(0, 0, w, h, DESIGN_W, DESIGN_H));

        // ---- server list ----
        ScrollBox serverList = root.addChild(new ScrollBox(180, 24, 496, 344).spacing(6).thumbColor(Theme.GREEN[0], Theme.BLUE[1], Theme.GREEN[2], 0.9f));
        for (int i = 0; i < servers.size(); i++) {
            serverList.addChild(buildRow(i));
        }

        // ---- bottom bar (controls group) ----
        Panel bottomBar = root.addChild(new Panel(167, 372, 520, 104, 0f, 0f, 0f, 0f));

        bottomBar.addChild(new Button(11, 10, 36, 36, "+", b -> {
            UIManager.get().closeAllGUIs();
            UIManager.get().openGUI(new AddServerScreen(windowWidth, windowHeight));
        }));

        bottomBar.addChild(new Button(57, 10, 90, 36, "Delete", b -> {
            if (selected < 0 || selected >= servers.size()) return;
            servers.remove(selected);
            if (selected < pings.size()) pings.remove(selected);
            selected = -1;
            ServerList.save(servers);
            rebuild();
        }));

        bottomBar.addChild(new Button(157, 10, 90, 36, "Join", b -> joinSelected()));

        bottomBar.addChild(new Button(371, 10, 140, 36, "Back", b -> {
            UIManager.get().closeAllGUIs();
            UIManager.get().openGUI(new MainMenuScreen(windowWidth, windowHeight));
        }));

        TextField ipField = bottomBar.addChild(new TextField(10, 62, 300, 34, "IP address"));
        TextField portField = bottomBar.addChild(new TextField(321, 60, 90, 34, "Port"));
        portField.setText(String.valueOf(GameServer.DEFAULT_PORT));
        bottomBar.addChild(new Button(421, 60, 90, 34, "Connect", b -> {
            String ip = ipField.getText().trim();
            String port = portField.getText().trim();
            if (ip.isEmpty()) return;
            String address = ip + (port.isEmpty() ? "" : ":" + port);
            ClientMain.onJoinServer(new ServerList.Entry("Direct: " + address, address));
        }));
    }

    /** One server row, matching the builder POC template (310x56). */
    private ServerRowPanel buildRow(int index) {
        ServerList.Entry e = servers.get(index);
        ServerRowPanel row = new ServerRowPanel(index);

        Label name = new Label(6.2f, 22.5f, e.name);
        name.textScale(0.8f);
        name.setBounds(6.2f, 22.5f, 86.8f, 18);
        row.addChild(name);

        Label addr = new Label(6.2f, 42.5f, e.address);
        addr.color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]);
        addr.setBounds(6.2f, 42.5f, 99.2f, 18);
        row.addChild(addr);

        // Right-side widgets must sit INSIDE the 310-wide template: the
        // canvas fraction-scales children against it, so anything authored
        // past x=310 overflows the row (and gets scissor-clipped) once the
        // ScrollBox stretches rows wider. Layout mirrors the builder POC:
        // players text right-aligned to x=305, ping bars top-right.
        Label players = new Label(240, 43.5f, "");
        players.textScale(0.8f);
        players.align(Label.ALIGN_RIGHT);
        players.setBounds(240, 43.5f, 65, 18);
        row.playersLabel = players;
        row.addChild(players);

        PingBars ping = new PingBars(282, 4);
        row.pingBars = ping;
        row.addChild(ping);

        return row;
    }

    private void joinSelected() {
        if (selected < 0 || selected >= servers.size()) return;
        ClientMain.onJoinServer(servers.get(selected));
    }

    /** Single click = select + highlight; double click = join. */
    private void rowClicked(int idx) {
        long now = System.nanoTime() / 1_000_000;
        if (idx == lastClickIndex && now - lastClickTime < 450) {
            selected = idx;
            joinSelected();
            return;
        }
        lastClickTime = now;
        lastClickIndex = idx;
        selected = idx;
        for (ServerRowPanel r : widgetsOf(ServerRowPanel.class)) {
            r.setSelected(r.index == selected);
        }
    }

    private void rebuild() {
        UIManager.get().closeAllGUIs();
        UIManager.get().openGUI(new ServerSelectScreen(windowWidth, windowHeight));
    }

    @Override
    public void onKeyPress(int key) {
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            UIManager.get().closeAllGUIs();
            UIManager.get().openGUI(new MainMenuScreen(windowWidth, windowHeight));
            return;
        }
        super.onKeyPress(key);
    }

    /** Row panel: selection/hover background, ping-driven label + bars. */
    private class ServerRowPanel extends Panel {
        final int index;
        Label playersLabel;
        PingBars pingBars;

        ServerRowPanel(int index) {
            super(0, 0, 310, 56,
                    Theme.PANEL[0], Theme.PANEL[1], Theme.PANEL[2], 0.9f);
            this.index = index;
        }

        @Override
        protected void renderWidget() {
            // background by state
            if (selected) {
                GLUIRenderer.drawPanel(x, y, width, height,
                        Theme.SELECTED[0], Theme.SELECTED[1], Theme.SELECTED[2], 0.95f);
            } else if (hovered) {
                GLUIRenderer.drawPanel(x, y, width, height,
                        Theme.HOVER[0], Theme.HOVER[1], Theme.HOVER[2], 0.95f);
            } else {
                GLUIRenderer.drawPanel(x, y, width, height,
                        Theme.PANEL[0], Theme.PANEL[1], Theme.PANEL[2], 0.9f);
            }
            GLUIRenderer.drawBorder(x, y, width, height, 1f,
                    Theme.BORDER[0], Theme.BORDER[1], Theme.BORDER[2], Theme.BORDER[3]);

            // live ping data
            if (playersLabel != null && pingBars != null && index < pings.size()) {
                ServerPinger.Result p = pings.get(index);
                if (p.state == ServerPinger.STATE_OK) {
                    playersLabel.setText(p.online + "/" + p.max);
                    playersLabel.color(Theme.GREEN[0], Theme.GREEN[1], Theme.GREEN[2], Theme.GREEN[3]);
                    if (p.pingMs < 60)       { pingBars.level(5).color(0.2f, 0.8f, 0.2f); }
                    else if (p.pingMs < 120) { pingBars.level(4).color(0.2f, 0.8f, 0.2f); }
                    else if (p.pingMs < 220) { pingBars.level(3).color(0.8f, 0.8f, 0.2f); }
                    else if (p.pingMs < 400) { pingBars.level(2).color(0.9f, 0.5f, 0.2f); }
                    else                     { pingBars.level(1).color(0.85f, 0.25f, 0.25f); }
                } else if (p.state == ServerPinger.STATE_PENDING) {
                    playersLabel.setText("...");
                    playersLabel.color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]);
                    pingBars.level(0).color(0.5f, 0.5f, 0.5f);
                } else {
                    playersLabel.setText("Offline");
                    playersLabel.color(Theme.TEXT_DIM[0], Theme.TEXT_DIM[1], Theme.TEXT_DIM[2], Theme.TEXT_DIM[3]);
                    pingBars.level(0).color(0.8f, 0.25f, 0.25f);
                }
            }

            // children (arrange + render), same as Container
            arrange();
            for (Widget child : getChildren()) {
                if (child.isVisible()) child.render();
            }
        }

        @Override
        public boolean onClick(float mouseX, float mouseY, int button) {
            boolean took = super.onClick(mouseX, mouseY, button);
            if (button == 0) rowClicked(index);
            return true; // a row always owns its click (selection)
        }
    }
}
