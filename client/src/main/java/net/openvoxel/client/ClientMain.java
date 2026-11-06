package net.openvoxel.client;

import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.Settings;
import net.openvoxel.engine.gui.PlayerInventory;
import net.openvoxel.engine.input.InputHandler;
import net.openvoxel.engine.item.ItemLoader;
import net.openvoxel.engine.item.Material;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.ui.UIManager;
import net.openvoxel.engine.world.AbstractBlock;
import net.openvoxel.client.net.AppearanceLoader;
import net.openvoxel.client.net.ClientInventory;
import net.openvoxel.engine.net.Protocol;
import net.openvoxel.client.net.NetClient;
import net.openvoxel.client.net.RemoteWorld;
import net.openvoxel.server.GameServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.joml.Vector3d;
import net.openvoxel.engine.entity.Entity;
import net.openvoxel.engine.entity.PlayerEntity;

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
    /** Bumped on every join attempt; in-flight join workers compare it to
     *  detect that a newer join superseded them. */
    private static final java.util.concurrent.atomic.AtomicInteger joinGen =
            new java.util.concurrent.atomic.AtomicInteger();
    private static int tickCounter;
    /** Last state actually sent to the server (send-on-change gate). */
    private static double lastSentX = Double.NEGATIVE_INFINITY, lastSentY, lastSentZ;
    private static float lastSentYaw, lastSentPitch;
    private static int lastSentFlags = -1;
    // Placeholder size for menu screens: Screen rebuilds on window resize,
    // so the constructor dimensions only matter until the first resize.
    private static final int DEFAULT_WINDOW_W = 1280;
    private static final int DEFAULT_WINDOW_H = 720;
    /** Set by net callbacks (reader thread), consumed by the game tick (render thread). */
    private static final AtomicReference<String> pendingLeave = new AtomicReference<>();

    public static void main(String[] args) {
        CrashReport.install();
        CrashReport.setStateSupplier(ClientMain::describeState);
        session = SessionInfo.fromArgs(args);
        // Client settings live next to the saves; the launch profile's
        // render distance only seeds them on first run.
        // Same for vsync: the --vsync launch arg seeds the first run,
        // the settings file wins after that.
        Settings.get().vsync = session.vsync != 0;
        Settings.get().attach(
                new java.io.File("./saves"), session.renderDistance);
        if (session.isLoggedIn()) {
            // Prefix only — enough to correlate with the auth server's
            // "device mismatch" log line, not enough to matter if leaked.
            System.out.println("[auth] device: " + session.deviceId.substring(0, 16) + "...");
        }

        VoxelEngine engine = new VoxelEngine(Settings.get().vsync ? 1 : 0, session.renderDistance);
        // Tell the server whenever the effective render distance changes so
        // chunk streaming stays in sync with client-side unloading.
        engine.setRenderDistanceListener(d -> {
            NetClient n = net;
            if (n != null) n.sendRenderDistance(d);
        });
        // Block items derive locally from the shared BlockType enum; custom
        // items arrive from the server via ITEM_REGISTRY at join (v12).
        ItemLoader.registerBlockItems();
        // Server-pushed plugin assets (v14) cache on disk; Texture
        // resolves this directory before classpath resources.
        Texture.setAssetCacheRoot(new java.io.File("asset-cache"));
        String version = ClientMain.class.getPackage().getImplementationVersion();
        engine.setVersion(version == null ? "0.0.0-Debug" : version);
        engine.setExitToMenuHandler(ClientMain::backToMenu);

        // I key opens the builder-designed inventory menu. Camera/input are
        // per-world, so install the factory each time a world is entered.
        engine.setWorldEnterHook(() -> engine.getCamera().getInputHandler()
                .setCustomInventory(() -> new InventoryMenuScreen(engine.getCamera())));

        // Menu screens need the window to exist; the engine calls this hook
        // after init, on the render thread — no spin-polling.
        engine.setFirstFrameHook(() -> {
            CrashReport.captureGlInfo(); // context is live here (render thread)
            UIManager.get().openGUI(new MainMenuScreen(DEFAULT_WINDOW_W, DEFAULT_WINDOW_H));
        });
        // Drain cross-thread GL work (appearance loader) once per frame.
        // (Remote-player rendering is added to this hook on world join.)
        // Phase 6: the inventory binder shares the hook (render thread, after
        // the UI pass) to refresh bound slots and draw the cursor stack.
        engine.setFrameHook(() -> {
            drainMainThreadQueue();
            InventoryBinder.frame();
        });
        // Window X while in a singleplayer world bypasses backToMenu; without
        // this the integrated server never stops and dirty chunks are lost.
        engine.setShutdownHook(ClientMain::disconnect);

        engine.start();
    }

    public static SessionInfo getSession() { return session; }

    public static NetClient getNet() { return net; }
    public static VoxelEngine getEngine() { return VoxelEngine.getEngine(); }

    /** Snapshot for crash reports: where the client was when it died. */
    private static String describeState() {
        StringBuilder sb = new StringBuilder();
        SessionInfo s = session;
        sb.append("Logged in: ").append(s != null && s.isLoggedIn());
        NetClient n = net;
        boolean connected = n != null && n.isRunning();
        sb.append("\nIn world: ").append(connected);
        if (connected) {
            sb.append(integratedServer != null ? " (singleplayer, integrated server)"
                                               : " (multiplayer)");
        }
        return sb.toString();
    }

    /** GL work must run on the render thread. Any thread can queue here;
     *  the engine drains the queue once per frame (see drainMainThreadQueue). */
    private static final ConcurrentLinkedQueue<Runnable> mainThreadQueue =
            new ConcurrentLinkedQueue<>();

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
            // The save's game mode is server-owned state (applied to every
            // join) — the integrated server has no /gamemode command, so
            // this is the only way a world switches between modes.
            integratedServer.setDefaultGameMode(worldEntry.gameMode);
            integratedServer.start(0); // ephemeral loopback port
            join("127.0.0.1", integratedServer.actualPort(), "singleplayer");
        } catch (IOException e) {
            System.out.println("[singleplayer] failed to start: " + e.getMessage());
            integratedServer = null;
            // Same path as a failed multiplayer join: drop to the error
            // dialog instead of leaving the player on a dead Play click.
            backToMenuWithError("Couldn't start singleplayer", e.getMessage());
        }
    }

    /**
     * Multiplayer: register the join-intent with the auth server (hasJoined
     * flow), then connect. serverId must match the server's configured id.
     */
    public static void onJoinServer(ServerList.Entry entry) {
        disconnect();
        String[] hp = splitHostPort(entry.address);
        if (hp == null) {
            // Bad host/port (Direct Connect typo, hand-edited servers.txt):
            // show the error dialog instead of dying in Integer.parseInt.
            UIManager.get().closeAllGUIs();
            UIManager.get().openGUI(new ErrorScreen(DEFAULT_WINDOW_W, DEFAULT_WINDOW_H,
                    "Invalid server address",
                    "\"" + entry.address + "\" is not a valid host[:port] address."));
            return;
        }
        final String serverId = hp[0] + ":" + hp[1];
        final int gen = joinGen.incrementAndGet();
        // Feedback first: the auth POST + TCP connect below run OFF the
        // render thread and can take seconds — the click must not freeze
        // the frame, but it also must not look like a dead button.
        UIManager.get().closeAllGUIs();
        UIManager.get().openGUI(new ConnectingScreen(DEFAULT_WINDOW_W, DEFAULT_WINDOW_H, entry.address));
        if (!session.isLoggedIn()) {
            join(hp[0], Integer.parseInt(hp[1]), serverId);
            return;
        }
        // /session/join is a blocking HTTP POST (up to 15s against a dead
        // auth server) — it used to run on the render thread and froze the
        // game on every Join click. Off-thread; results marshal back.
        Thread t = new Thread(() -> {
            String err = registerJoinIntent(serverId);
            if (gen != joinGen.get()) return; // superseded by a newer join/leave
            if (err != null) {
                System.out.println("[multiplayer] /session/join failed: " + err);
                ClientMain.runOnMainThread(() ->
                        backToMenuWithError("Cannot join multiplayer", err));
                return;
            }
            ClientMain.runOnMainThread(() ->
                    join(hp[0], Integer.parseInt(hp[1]), serverId));
        }, "net-join");
        t.setDaemon(true);
        t.start();
    }

    private static void join(String host, int port, String serverId) {
        pendingLeave.set(null);
        // Feedback while the (off-thread, below) connect runs; replaced by
        // world entry on success or the error screen on failure.
        UIManager.get().closeAllGUIs();
        UIManager.get().openGUI(new ConnectingScreen(DEFAULT_WINDOW_W, DEFAULT_WINDOW_H,
                host + ":" + port));
        RemoteWorld world = new RemoteWorld();
        net = new NetClient(world, new NetClient.Listener() {
            @Override
            public void onWelcome(double x, double y, double z, float health) {
                // connect() runs on the net-connect worker; engine/UI state
                // is render-thread-only — marshal the world entry back.
                ClientMain.runOnMainThread(() -> {
                if (net == null) return; // disconnected while connecting
                VoxelEngine engine = VoxelEngine.getEngine();
                UIManager.get().closeAllGUIs();
                engine.enterWorld(world);
                // Entity wiring: remote players register their entities in the
                // world's entity list; the local player is an entity too.
                net.getRemotePlayers().attachWorld(world);
                engine.getLocalPlayer().position.set(x, y, z);
                engine.getLocalPlayer().health = health; // saved entity state
                engine.getCamera().setPosition(x, y, z);
                engine.setSpawnPoint(x, y, z);
                // Sneak while riding asks the server to dismount us.
                engine.setRideDismountHook(() -> {
                    NetClient c = net;
                    if (c != null && c.isRunning()) c.sendDismount();
                });
                // Own appearance: skin + custom model from the auth server.
                AppearanceLoader.loadAsync();
                // Remote players: the renderer calls us with the live
                // projection/view matrices each frame (render thread). dt is
                // the real time between frames (clamped so a hitch/debugger
                // pause doesn't fling animations), not an assumed 60 fps.
                final long[] lastRenderNs = {0}; // 0 = first frame after join
                engine.getRenderer().setExtraRenderHook((proj, view) -> {
                    NetClient c = net;
                    if (c != null && c.isRunning()) {
                        long now = System.nanoTime();
                        float dt = lastRenderNs[0] == 0 ? 1f / 60f
                                : Math.min((now - lastRenderNs[0]) / 1_000_000_000f, 0.25f);
                        lastRenderNs[0] = now;
                        c.getRemotePlayers().render(dt, proj, view);
                        c.getFallingBlocks().render(dt, proj, view);
                        c.getItemDrops().render(dt, proj, view);
                        // First-person held item would hook in here (own-hand
                        // pass, first person only) — out of scope for now.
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
                // Death-screen respawn: request, don't reset — the server
                // answers with SPAWN (position) + HEALTH.
                engine.setRespawnRequestHook(() -> {
                    if (conn != null && conn.isRunning()) conn.sendRespawn();
                });
                // Interact arm swing: local renderer plays it immediately
                // (InputHandler), this relays it so others see it too.
                engine.setInteractHook(() -> {
                    if (conn != null && conn.isRunning()) conn.sendSwing();
                });
                // Creative palette: the server grants the main hand (v11).
                // Client-side gate mirrors the server's: survival players
                // can't even ask (the server would refuse anyway).
                PlayerInventory.selectionHook = type -> {
                    if (engine.getLocalPlayer().gameMode != Protocol.MODE_CREATIVE) return;
                    if (conn != null && conn.isRunning()) conn.sendCreativeSetHeld(type.getId());
                };
                // Mouse wheel selects hotbar slots: pointer semantics, the
                // main hand simply points at the selected slot. Predicted
                // locally for instant HUD feedback, confirmed by the
                // selection byte riding every INVENTORY_SYNC.
                InputHandler.hotbarScrollHook = step -> {
                    net.openvoxel.engine.entity.PlayerEntity p = engine.getLocalPlayer();
                    if (p == null) return;
                    int sel = Math.floorMod(p.hotbarSelection() + step, 10);
                    p.setHotbarSelection(sel);
                    java.util.function.Consumer<net.openvoxel.engine.item.ItemStack> vis =
                            ClientInventory.mainHandVisualHook;
                    if (vis != null) vis.accept(p.mainHand());
                    if (conn != null && conn.isRunning())
                    conn.sendSlotClick(0, 40 + sel, Protocol.CLICK_HOTBAR);
                };
                // First-person block-in-hand follows the authoritative hand:
                // a server-confirmed block item shows in the view; anything
                // else (empty hand, plain items) leaves the palette's pick.
                ClientInventory.mainHandVisualHook = stack -> {
                    if (stack != null && stack.material() != null
                            && stack.material().block() != null) {
                        engine.getCamera().setBlockInHand(new AbstractBlock(stack.material().block()));
                    }
                };
                // Phase 6: right-clicking a container block will also send
                // OPEN_CONTAINER (NetClient.sendOpenContainer) once the
                // container UI exists. The client tracks no block entities,
                // so there is nothing to gate the send on yet.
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
                    // Apply queued chunk/block data from the net reader on
                    // THIS thread — world mutation stays render-thread-only.
                    conn.applyPendingEdits();
                    // RTT probe every 32 game ticks (~1.6s at 20 TPS).
                    // tickCounter is static and intentionally never reset:
                    // only the period matters here, not the phase.
                    if ((++tickCounter & 31) == 0) conn.sendPing();
                    // Bandwidth: send only on change (move/look/pose) plus a
                    // 0.8s heartbeat. The server relays what it receives, so
                    // an idle player costs ~one 22-byte frame per second
                    // instead of 42 bytes x 20Hz.
                    Vector3d pos = engine.getCamera().getPosition();
                    float yaw = -engine.getCamera().getYaw();
                    float pitch = engine.getCamera().getPitch();
                    int flags = engine.getPoseFlags();
                    boolean changed = Math.abs(pos.x - lastSentX) > 0.01
                            || Math.abs(pos.y - lastSentY) > 0.01
                            || Math.abs(pos.z - lastSentZ) > 0.01
                            || Math.abs(yaw - lastSentYaw) > 0.5f
                            || Math.abs(pitch - lastSentPitch) > 0.5f
                            || flags != lastSentFlags;
                    if (changed || (tickCounter & 15) == 0) {
                        conn.sendPlayerPos(pos.x, pos.y, pos.z, yaw, pitch, flags);
                        lastSentX = pos.x; lastSentY = pos.y; lastSentZ = pos.z;
                        lastSentYaw = yaw; lastSentPitch = pitch; lastSentFlags = flags;
                    }
                });

                System.out.println("[net] joined " + host + ":" + port);
                });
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
            @Override
            public void onHealth(float health, boolean dead) {
                // Net-reader thread: entity fields are plain floats/booleans
                // read on the render thread — a torn write is cosmetic at
                // worst (one frame of stale hearts).
                VoxelEngine.getEngine().applyServerHealth(health, dead);
            }
            @Override
            public void onServerSpawn(double x, double y, double z, boolean isRespawn) {
                // Net thread: the camera snap must not tear against the
                // render thread's physics/view read — queue it.
                VoxelEngine.getEngine().runOnMainThread(
                        () -> VoxelEngine.getEngine().applyServerSpawn(x, y, z, isRespawn));
            }
            @Override
            public void onRide(int vehicleEntityId) {
                // Server told us we mounted (id > 0), stood us up (0), or
                // sat us down with no vehicle (-1). Vehicles resolve from
                // the client-side entity trackers; the engine tick seats us.
                NetClient c = net;
                VoxelEngine.getEngine().runOnMainThread(() -> {
                    PlayerEntity me = VoxelEngine.getEngine().getLocalPlayer();
                    if (me == null) return;
                    if (vehicleEntityId == 0) { // stand up
                        me.stopRiding();
                        me.setSitting(false);
                        VoxelEngine.getEngine().getPhysics().resetFall();
                        return;
                    }
                    if (vehicleEntityId < 0) { // sit (no vehicle)
                        me.stopRiding();
                        me.setSitting(true);
                        return;
                    }
                    Entity vehicle = c != null
                            ? c.getFallingBlocks().getEntity(vehicleEntityId) : null;
                    if (vehicle != null) {
                        me.setSitting(false);
                        me.startRiding(vehicle);
                    }
                });
            }
        });
        // Phase 6: bind slotId'd ItemSlots to the session's inventory mirror.
        // Installed before connect() so no early INVENTORY_SYNC is missed;
        // the listener fires on the render thread (runOnMainThread).
        InventoryBinder.install(net);
        // Connect OFF the render thread: DNS + TCP + handshake can take
        // seconds (dead server, filtered host) and used to freeze the frame
        // on a Join click. onWelcome marshals back (see the listener above).
        final NetClient client = net;
        Thread connector = new Thread(() -> {
            try {
                client.connect(host, port, session, serverId);
            } catch (IOException e) {
                ClientMain.runOnMainThread(() -> {
                    System.out.println("[net] connect failed: " + e.getMessage());
                    if (net != client) return; // superseded by a newer join/leave
                    InventoryBinder.uninstall();
                    net = null;
                    UIManager.get().closeAllGUIs();
                    UIManager.get().openGUI(new ErrorScreen(DEFAULT_WINDOW_W, DEFAULT_WINDOW_H,
                            "Couldn't connect", e.getMessage()));
                });
            }
        }, "net-connect");
        connector.setDaemon(true);
        connector.start();
    }

    /** Back to the menu; drops the connection (and integrated server, if any). */
    public static void disconnect() {
        joinGen.incrementAndGet(); // invalidate any in-flight join worker
        // Null BEFORE closing so the reader thread's onDisconnected sees this
        // as user-initiated and doesn't queue a "Connection lost".
        NetClient c = net;
        net = null;
        InventoryBinder.uninstall(); // phase 6: drop the dead session binding
        // v12: the server-pushed item set belongs to THIS session — drop it
        // so the next join starts from the local baseline (no cross-server
        // id collisions). No-op in singleplayer (integrated = baseline).
        Material.clearSyncedRegistry();
        if (c != null) c.disconnect();
        // Remote player GL resources die with the world.
        if (c != null) { c.getRemotePlayers().clear(); c.getFallingBlocks().clear(); c.getItemDrops().clear(); }
        VoxelEngine engine = VoxelEngine.getEngine();
        if (engine != null && engine.getRenderer() != null) {
            engine.getRenderer().setExtraRenderHook(null);
        }
        if (integratedServer != null) { integratedServer.stop(); integratedServer = null; }
        if (engine != null && engine.isWorldActive()) engine.exitWorld();
    }

    public static void backToMenu() {
        disconnect();
        UIManager.get().closeAllGUIs();
        UIManager.get().openGUI(new MainMenuScreen(DEFAULT_WINDOW_W, DEFAULT_WINDOW_H));
    }

    /** Drop everything and show the error dialog (kicks, drops, failures). */
    public static void backToMenuWithError(String title, String message) {
        disconnect();
        UIManager.get().closeAllGUIs();
        UIManager.get().openGUI(new ErrorScreen(DEFAULT_WINDOW_W, DEFAULT_WINDOW_H, title, message));
    }

    /** Splits "host[:port]" for join. Returns null when the address is
     *  unusable (blank host, non-numeric or out-of-range port). IPv6:
     *  "[::1]:25565" unwraps the brackets; a bare IPv6 literal (more than
     *  one colon, no brackets) means host-only with the default port. */
    private static String[] splitHostPort(String address) {
        if (address == null) return null;
        address = address.trim();
        String host, port = String.valueOf(GameServer.DEFAULT_PORT);
        if (address.startsWith("[")) { // [v6host] or [v6host]:port
            int end = address.indexOf(']');
            if (end < 0) return null;
            host = address.substring(1, end);
            if (address.length() > end + 1) {
                if (address.charAt(end + 1) != ':') return null;
                port = address.substring(end + 2);
            }
        } else {
            int first = address.indexOf(':');
            if (first < 0) {
                host = address; // host only, default port
            } else if (first == address.lastIndexOf(':')) {
                host = address.substring(0, first); // exactly one colon: host:port
                port = address.substring(first + 1);
            } else {
                host = address; // bare IPv6 literal, no port
            }
        }
        if (host.isEmpty()) return null;
        try {
            int p = Integer.parseInt(port);
            if (p < 1 || p > 65535) return null;
        } catch (NumberFormatException e) {
            return null;
        }
        return new String[]{host, port};
    }

    /** POST /session/join { serverId } with the launcher token. Returns error or null. */
    private static String registerJoinIntent(String serverId) {
        HttpURLConnection http = null;
        try {
            http = (HttpURLConnection)
                    new URL(session.authServer + "/session/join").openConnection();
            // Runs on the render thread (UI click): never let a dead auth
            // server freeze the frame (same bounds as AppearanceLoader).
            http.setConnectTimeout(5000);
            http.setReadTimeout(10000);
            http.setRequestMethod("POST");
            http.setRequestProperty("Authorization", "Bearer " + session.token);
            http.setRequestProperty("X-Device-Id", session.deviceId);
            http.setRequestProperty("Content-Type", "application/json");
            http.setDoOutput(true);
            byte[] body = ("{\"serverId\":\"" + jsonEscape(serverId) + "\"}").getBytes("UTF-8");
            try (OutputStream os = http.getOutputStream()) { os.write(body); }
            int code = http.getResponseCode();
            if (code == 200) return null;
            // Surface the auth server's message (e.g. "you are banned from
            // multiplayer") instead of a bare status code.
            String msg = null;
            try (InputStream in = http.getErrorStream()) {
                if (in != null) {
                    String errBody = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    Matcher m = Pattern.compile("\"error\"\\s*:\\s*\"([^\"]+)\"").matcher(errBody);
                    if (m.find()) msg = m.group(1);
                }
            }
            return msg != null ? msg : "HTTP " + code;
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
