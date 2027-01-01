package net.openvoxel.client;

import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.Settings;
import net.openvoxel.engine.input.InputHandler;
import net.openvoxel.engine.item.ItemLoader;
import net.openvoxel.engine.item.Material;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.ui.UIManager;
import net.openvoxel.engine.world.AbstractBlock;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.BlockState;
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
import net.openvoxel.engine.world.block.Block;

public class ClientMain {
    private static SessionInfo session;
    private static GameServer integratedServer;
    private static NetClient net;
    private static final java.util.concurrent.atomic.AtomicInteger joinGen =
            new java.util.concurrent.atomic.AtomicInteger();
    private static int tickCounter;
    private static double lastSentX = Double.NEGATIVE_INFINITY, lastSentY, lastSentZ;
    private static float lastSentYaw, lastSentPitch;
    private static int lastSentFlags = -1;
    private static final int DEFAULT_WINDOW_W = 1280;
    private static final int DEFAULT_WINDOW_H = 720;
    private static final AtomicReference<String> pendingLeave = new AtomicReference<>();

    public static void main(String[] args) {
        CrashReport.install();
        CrashReport.setStateSupplier(ClientMain::describeState);
        session = SessionInfo.fromArgs(args);
        Settings.get().vsync = session.vsync != 0;
        Settings.get().attach(
                new java.io.File("./saves"), session.renderDistance);
        if (session.isLoggedIn()) {
            System.out.println("[auth] device: " + session.deviceId.substring(0, 16) + "...");
        }

        VoxelEngine engine = new VoxelEngine(Settings.get().vsync ? 1 : 0, session.renderDistance);
        engine.setRenderDistanceListener(d -> {
            NetClient n = net;
            if (n != null) n.sendRenderDistance(d);
        });
        ItemLoader.registerBlockItems();
        Texture.setAssetCacheRoot(new java.io.File("asset-cache"));
        String version = ClientMain.class.getPackage().getImplementationVersion();
        engine.setVersion(version == null ? "0.0.0-Debug" : version);
        engine.setExitToMenuHandler(ClientMain::backToMenu);

        engine.setWorldEnterHook(() -> {
            InputHandler input = engine.getCamera().getInputHandler();
            input.setCustomInventory(() -> new InventoryMenuScreen(engine.getCamera()));
        input.setCustomCrafting(() -> new CraftingBenchScreen(engine.getCamera()));
            input.setCreativeInventory(() -> new CreativeInventoryScreen(engine.getCamera()));
        });

        engine.setFirstFrameHook(() -> {
            CrashReport.captureGlInfo(); // context is live here (render thread)
            UIManager.get().openGUI(new MainMenuScreen(DEFAULT_WINDOW_W, DEFAULT_WINDOW_H));
        });

        engine.setFrameHook(() -> {
            drainMainThreadQueue();
            InventoryBinder.frame();
        });
        engine.setShutdownHook(ClientMain::disconnect);

        engine.start();
    }

    public static SessionInfo getSession() { return session; }

    public static NetClient getNet() { return net; }
    public static VoxelEngine getEngine() { return VoxelEngine.getEngine(); }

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

    private static final ConcurrentLinkedQueue<Runnable> mainThreadQueue =
            new ConcurrentLinkedQueue<>();

    public static void runOnMainThread(Runnable r) {
        mainThreadQueue.add(r);
    }

    public static void drainMainThreadQueue() {
        Runnable r;
        while ((r = mainThreadQueue.poll()) != null) {
            try { r.run(); }
            catch (Exception e) { System.out.println("[main-queue] task failed: " + e.getMessage()); }
        }
    }

    public static void startSingleplayer(WorldSaves.Entry worldEntry) {
        disconnect();
        try {
            WorldSaves.touch(worldEntry);
            integratedServer = new GameServer(worldEntry.seed, false, null, "singleplayer", worldEntry.dir);
            integratedServer.setDefaultGameMode(worldEntry.gameMode);
            integratedServer.start(0);
            join("127.0.0.1", integratedServer.actualPort(), "singleplayer");
        } catch (IOException e) {
            System.out.println("[singleplayer] failed to start: " + e.getMessage());
            integratedServer = null;
            backToMenuWithError("Couldn't start singleplayer", e.getMessage());
        }
    }

    public static void onJoinServer(ServerList.Entry entry) {
        disconnect();
        String[] hp = splitHostPort(entry.address);
        if (hp == null) {
            UIManager.get().closeAllGUIs();
            UIManager.get().openGUI(new ErrorScreen(DEFAULT_WINDOW_W, DEFAULT_WINDOW_H,
                    "Invalid server address",
                    "\"" + entry.address + "\" is not a valid host[:port] address."));
            return;
        }
        final String serverId = hp[0] + ":" + hp[1];
        final int gen = joinGen.incrementAndGet();
        UIManager.get().closeAllGUIs();
        UIManager.get().openGUI(new ConnectingScreen(DEFAULT_WINDOW_W, DEFAULT_WINDOW_H, entry.address));
        if (!session.isLoggedIn()) {
            join(hp[0], Integer.parseInt(hp[1]), serverId);
            return;
        }

        Thread t = new Thread(() -> {
            String err = registerJoinIntent(serverId);
            if (gen != joinGen.get()) return;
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

        UIManager.get().closeAllGUIs();
        UIManager.get().openGUI(new ConnectingScreen(DEFAULT_WINDOW_W, DEFAULT_WINDOW_H,
                host + ":" + port));
        RemoteWorld world = new RemoteWorld();
        net = new NetClient(world, new NetClient.Listener() {
            @Override
            public void onWelcome(double x, double y, double z, float health) {
                ClientMain.runOnMainThread(() -> {
                if (net == null) return;
                VoxelEngine engine = VoxelEngine.getEngine();
                UIManager.get().closeAllGUIs();
                engine.enterWorld(world);
                net.getRemotePlayers().attachWorld(world);
                net.getDebugEntities().attachWorld(world);
                engine.getLocalPlayer().position.set(x, y, z);
                engine.getLocalPlayer().health = health;
                engine.getCamera().setPosition(x, y, z);
                engine.setSpawnPoint(x, y, z);
                engine.setRideDismountHook(() -> {
                    NetClient c = net;
                    if (c != null && c.isRunning()) c.sendDismount();
                });
                AppearanceLoader.loadAsync();
                final long[] lastRenderNs = {0};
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
                        c.getDebugEntities().render(dt, proj, view);
                    }
                });

                NetClient conn = net;
                conn.registerDebugInfo();
                engine.setChatSendHook(msg -> {
                    if (conn != null && conn.isRunning()) conn.sendChat(msg);
                });
                engine.setRespawnRequestHook(() -> {
                    if (conn != null && conn.isRunning()) conn.sendRespawn();
                });
                engine.setInteractHook(() -> {
                    if (conn != null && conn.isRunning()) conn.sendSwing();
                });
                CreativeInventoryScreen.selectionHook = type -> {
                    if (engine.getLocalPlayer().gameMode != Protocol.MODE_CREATIVE) return;
                    if (conn != null && conn.isRunning()) conn.sendCreativeSetHeld(type.getId());
                };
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
                ClientInventory.mainHandVisualHook = stack -> {
                    if (stack != null && stack.material() != null
                            && stack.material().block() != null) {
                        engine.getCamera().setBlockInHand(new AbstractBlock(stack.material().block()));
                    } else {
                        engine.getCamera().setBlockInHand(new AbstractBlock(BlockRegistry.AIR));
                    }
                };
                engine.setPickBlockHook(type -> {
                    if (conn != null && conn.isRunning()) conn.sendPickBlock(type.getId());
                });
                engine.setBlockUseHook((bx, by, bz, state) -> {
                    if (BlockState.typeId(state) != BlockRegistry.WORKSTATION.getId()) return false;
                    UIManager.get().openGUI(new CraftingBenchScreen(engine.getCamera()));
                    return true;
                });
                engine.setBlockEditSink((bx, by, bz, block) -> {
                    if (conn == null || !conn.isRunning()) return false;
                    conn.sendSetBlock(bx, by, bz, block.getState());
                    world.applyBlockUpdate(bx, by, bz, block.getState());
                    engine.getRenderer().invalidateBlock(bx, by, bz);
                    return true;
                });
                engine.setWorldTickHook(() -> {
                    String leave = pendingLeave.getAndSet(null);
                    if (leave != null) {
                        backToMenuWithError("Disconnected", leave);
                        return;
                    }
                    if (conn == null || !conn.isRunning()) return;
                    conn.applyPendingEdits();
                    ++tickCounter; // network thread sends RTT probes independently of rendering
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
                if (net != null) pendingLeave.compareAndSet(null, "Connection lost");
            }
            @Override
            public void onHealth(float health, boolean dead) {
                VoxelEngine.getEngine().applyServerHealth(health, dead);
            }
            @Override
            public void onServerSpawn(double x, double y, double z, boolean isRespawn) {
                VoxelEngine.getEngine().runOnMainThread(
                        () -> VoxelEngine.getEngine().applyServerSpawn(x, y, z, isRespawn));
            }
            @Override
            public void onRide(int vehicleEntityId) {
                NetClient c = net;
                VoxelEngine.getEngine().runOnMainThread(() -> {
                    PlayerEntity me = VoxelEngine.getEngine().getLocalPlayer();
                    if (me == null) return;
                    if (vehicleEntityId == 0) {
                        me.stopRiding();
                        me.setSitting(false);
                        VoxelEngine.getEngine().getPhysics().resetFall();
                        return;
                    }
                    if (vehicleEntityId < 0) {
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
        InventoryBinder.install(net);
        final NetClient client = net;
        Thread connector = new Thread(() -> {
            try {
                client.connect(host, port, session, serverId);
            } catch (IOException e) {
                ClientMain.runOnMainThread(() -> {
                    System.out.println("[net] connect failed: " + e.getMessage());
                    if (net != client) return;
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

    public static void disconnect() {
        joinGen.incrementAndGet();
        NetClient c = net;
        net = null;
        InventoryBinder.uninstall();
        Material.clearSyncedRegistry();
        if (c != null) c.disconnect();
        if (c != null) { c.getRemotePlayers().clear(); c.getFallingBlocks().clear(); c.getItemDrops().clear(); c.getDebugEntities().clear(); }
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

    public static void backToMenuWithError(String title, String message) {
        disconnect();
        UIManager.get().closeAllGUIs();
        UIManager.get().openGUI(new ErrorScreen(DEFAULT_WINDOW_W, DEFAULT_WINDOW_H, title, message));
    }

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
                host = address;
            } else if (first == address.lastIndexOf(':')) {
                host = address.substring(0, first);
                port = address.substring(first + 1);
            } else {
                host = address;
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

    private static String registerJoinIntent(String serverId) {
        HttpURLConnection http = null;
        try {
            http = (HttpURLConnection)
                    new URL(session.authServer + "/session/join").openConnection();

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
