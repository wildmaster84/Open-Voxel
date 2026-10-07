package game;

import engine.VoxelEngine;
import engine.ui.UIManager;
import game.net.NetClient;
import game.net.RemoteWorld;
import org.joml.Vector3f;
import server.GameServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Open-Voxel game client. Boots into the main menu.
 *
 * Singleplayer runs an internal (integrated) server on loopback and joins it
 * through the exact same netcode as multiplayer — one world path, no special
 * casing. Multiplayer joins a remote server from the server list.
 */
public class ClientMain {
    private static SessionInfo session;
    private static GameServer integratedServer; // singleplayer only
    private static NetClient net;
    private static int tickCounter;
    /** Set by net callbacks (reader thread), consumed by the game tick (render thread). */
    private static final java.util.concurrent.atomic.AtomicReference<String> pendingLeave =
            new java.util.concurrent.atomic.AtomicReference<>();

    public static void main(String[] args) {
        session = SessionInfo.fromArgs(args);

        VoxelEngine engine = new VoxelEngine(session.vsync, session.renderDistance);
        String version = ClientMain.class.getPackage().getImplementationVersion();
        engine.setVersion(version == null ? "0.0.0-Debug" : version);
        engine.setExitToMenuHandler(ClientMain::backToMenu);

        // Menu screens need the window to exist; the engine calls this hook
        // after init, on the render thread — no spin-polling.
        engine.setFirstFrameHook(() ->
                UIManager.get().openGUI(new MainMenuScreen(1280, 720)));
        // Drain cross-thread GL work (appearance loader) once per frame.
        // (Remote-player rendering is added to this hook on world join.)
        engine.setFrameHook(ClientMain::drainMainThreadQueue);
        // Window X while in a singleplayer world bypasses backToMenu; without
        // this the integrated server never stops and dirty chunks are lost.
        engine.setShutdownHook(ClientMain::disconnect);

        engine.start();
    }

    public static SessionInfo getSession() { return session; }
    public static NetClient getNet() { return net; }
    public static VoxelEngine getEngine() { return VoxelEngine.getEngine(); }

    /** GL work must run on the render thread. Any thread can queue here;
     *  the engine drains the queue once per frame (see drainMainThreadQueue). */
    private static final java.util.concurrent.ConcurrentLinkedQueue<Runnable> mainThreadQueue =
            new java.util.concurrent.ConcurrentLinkedQueue<>();

    public static void runOnMainThread(Runnable r) {
        mainThreadQueue.add(r);
    }

    /** Called from the engine's frame loop (render thread). */
    public static void drainMainThreadQueue() {
        Runnable r;
        while ((r = mainThreadQueue.poll()) != null) {
            try { r.run(); }
            catch (Exception e) { System.out.println("[main-queue] task failed: " + e.getMessage()); }
        }
    }

    /** Singleplayer: start the integrated loopback server on a saved world and join it. */
    public static void startSingleplayer(WorldSaves.Entry worldEntry) {
        disconnect();
        try {
            WorldSaves.touch(worldEntry);
            integratedServer = new GameServer(worldEntry.seed, false, null, "singleplayer", worldEntry.dir);
            integratedServer.start(0); // ephemeral loopback port
            join("127.0.0.1", integratedServer.actualPort(), "singleplayer");
        } catch (IOException e) {
            System.out.println("[singleplayer] failed to start: " + e.getMessage());
            integratedServer = null;
        }
    }

    /**
     * Multiplayer: register the join-intent with the auth server (hasJoined
     * flow), then connect. serverId must match the server's configured id.
     */
    public static void onJoinServer(ServerList.Entry entry) {
        disconnect();
        String[] hp = splitHostPort(entry.address);
        String serverId = hp[0] + ":" + hp[1];
        if (session.isLoggedIn()) {
            String err = registerJoinIntent(serverId);
            if (err != null) {
                System.out.println("[multiplayer] /session/join failed: " + err);
            }
        }
        join(hp[0], Integer.parseInt(hp[1]), serverId);
    }

    private static void join(String host, int port, String serverId) {
        pendingLeave.set(null);
        RemoteWorld world = new RemoteWorld();
        net = new NetClient(world, new NetClient.Listener() {
            @Override
            public void onWelcome(float x, float y, float z, float health) {
                VoxelEngine engine = VoxelEngine.getEngine();
                UIManager.get().closeAllGUIs();
                engine.enterWorld(world);
                // Entity wiring: remote players register their entities in the
                // world's entity list; the local player is an entity too.
                net.getRemotePlayers().attachWorld(world);
                engine.getLocalPlayer().position.set(x, y, z);
                engine.getLocalPlayer().health = health; // saved entity state
                engine.getCamera().setPosition(new Vector3f(x, y, z));
                engine.setSpawnPoint(x, y, z);
                // Own appearance: skin + custom model from the auth server.
                game.net.AppearanceLoader.loadAsync();
                // Remote players: the renderer calls us with the live
                // projection/view matrices each frame (render thread).
                engine.getRenderer().setExtraRenderHook((proj, view) -> {
                    NetClient c = net;
                    if (c != null && c.isRunning()) {
                        c.getRemotePlayers().render(1f / 60f, proj, view);
                        c.getFallingBlocks().render(1f / 60f, proj, view);
                    }
                });

                // Block edits: predict locally (instant feedback), then send to
                // the server. The authoritative BLOCK_UPDATE echo re-applies the
                // same state (no-op) or corrects a rejected edit.
                NetClient conn = net;
                conn.registerDebugInfo();
                // Chat: route ChatScreen submissions to the server.
                engine.setChatSendHook(msg -> {
                    if (conn != null && conn.isRunning()) conn.sendChat(msg);
                });
                // Interact arm swing: local renderer plays it immediately
                // (InputHandler), this relays it so others see it too.
                engine.setInteractHook(() -> {
                    if (conn != null && conn.isRunning()) conn.sendSwing();
                });
                engine.setBlockEditSink((bx, by, bz, block) -> {
                    if (conn == null || !conn.isRunning()) return false;
                    conn.sendSetBlock(bx, by, bz, block.getState());
                    // Predict against the loaded world only — never auto-create
                    // an empty chunk (matches the echo path's guard).
                    world.applyBlockUpdate(bx, by, bz, block.getState());
                    engine.getRenderer().invalidateBlock(bx, by, bz);
                    return true;
                });
                // Stream position at game-tick rate so the server can send new chunks.
                engine.setWorldTickHook(() -> {
                    // A drop/kick lands here on the render thread, where world
                    // teardown (GL calls) is safe.
                    String leave = pendingLeave.getAndSet(null);
                    if (leave != null) {
                        backToMenuWithError("Disconnected", leave);
                        return;
                    }
                    if (conn == null || !conn.isRunning()) return;
                    // RTT probe ~1x/sec (20 game ticks).
                    if ((++tickCounter & 31) == 0) conn.sendPing();
                    // Apply queued chunk/block data from the net reader on
                    // THIS thread — world mutation stays render-thread-only.
                    conn.applyPendingEdits();
                    Vector3f pos = engine.getCamera().getPosition();
                    conn.sendPlayerPos(pos.x, pos.y, pos.z,
                            -engine.getCamera().getYaw(), engine.getCamera().getPitch(),
                            engine.getLocalPlayer().health, engine.getPoseFlags());
                });

                System.out.println("[net] joined " + host + ":" + port);
            }
            @Override
            public void onKicked(String reason) {
                System.out.println("[net] kicked: " + reason);
                pendingLeave.compareAndSet(null, "Kicked: " + reason);
            }
            @Override
            public void onDisconnected() {
                System.out.println("[net] disconnected");
                // User-initiated leaves null out net first; only report real drops.
                if (net != null) pendingLeave.compareAndSet(null, "Connection lost");
            }
        });
        try {
            net.connect(host, port, session, serverId);
        } catch (IOException e) {
            System.out.println("[net] connect failed: " + e.getMessage());
            net = null;
            UIManager.get().closeAllGUIs();
            UIManager.get().openGUI(new ErrorScreen(1280, 720, "Couldn't connect", e.getMessage()));
        }
    }

    /** Back to the menu; drops the connection (and integrated server, if any). */
    public static void disconnect() {
        // Null BEFORE closing so the reader thread's onDisconnected sees this
        // as user-initiated and doesn't queue a "Connection lost".
        NetClient c = net;
        net = null;
        if (c != null) c.disconnect();
        // Remote player GL resources die with the world.
        if (c != null) { c.getRemotePlayers().clear(); c.getFallingBlocks().clear(); }
        VoxelEngine engine0 = VoxelEngine.getEngine();
        if (engine0 != null && engine0.getRenderer() != null) {
            engine0.getRenderer().setExtraRenderHook(null);
        }
        if (integratedServer != null) { integratedServer.stop(); integratedServer = null; }
        VoxelEngine engine = VoxelEngine.getEngine();
        if (engine != null && engine.isWorldActive()) engine.exitWorld();
    }

    public static void backToMenu() {
        disconnect();
        UIManager.get().closeAllGUIs();
        UIManager.get().openGUI(new MainMenuScreen(1280, 720));
    }

    /** Drop everything and show the error dialog (kicks, drops, failures). */
    public static void backToMenuWithError(String title, String message) {
        disconnect();
        UIManager.get().closeAllGUIs();
        UIManager.get().openGUI(new ErrorScreen(1280, 720, title, message));
    }

    private static String[] splitHostPort(String address) {
        int colon = address.lastIndexOf(':');
        if (colon > 0) return new String[]{address.substring(0, colon), address.substring(colon + 1)};
        return new String[]{address, String.valueOf(GameServer.DEFAULT_PORT)};
    }

    /** POST /session/join { serverId } with the launcher token. Returns error or null. */
    private static String registerJoinIntent(String serverId) {
        HttpURLConnection http = null;
        try {
            http = (HttpURLConnection)
                    new URL(session.authServer + "/session/join").openConnection();
            http.setRequestMethod("POST");
            http.setRequestProperty("Authorization", "Bearer " + session.token);
            http.setRequestProperty("Content-Type", "application/json");
            http.setDoOutput(true);
            byte[] body = ("{\"serverId\":\"" + jsonEscape(serverId) + "\"}").getBytes("UTF-8");
            try (OutputStream os = http.getOutputStream()) { os.write(body); }
            int code = http.getResponseCode();
            return code == 200 ? null : "HTTP " + code;
        } catch (Exception e) {
            return e.getMessage();
        } finally {
            if (http != null) http.disconnect();
        }
    }

    /** Minimal JSON string escaping — serverId is user-entered, never trust it raw. */
    private static String jsonEscape(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.toString();
    }
}
