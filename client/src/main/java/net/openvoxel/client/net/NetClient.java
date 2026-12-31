package net.openvoxel.client.net;

import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.client.ClientMain;
import net.openvoxel.client.ServerUiScreen;
import net.openvoxel.client.SessionInfo;
import net.openvoxel.client.UiTextures;

import java.io.DataInputStream;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import net.openvoxel.engine.entity.PlayerEntity;
import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.item.Material;
import net.openvoxel.engine.net.packet.*;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.ui.ChatHud;
import net.openvoxel.engine.ui.DebugInfo;

public class NetClient {
    public static final boolean PACKET_DEBUG =
            Boolean.getBoolean("openvoxel.netdebug");

    public interface Listener {
        void onWelcome(double spawnX, double spawnY, double spawnZ, float health);
        void onKicked(String reason);
        void onDisconnected();
        void onHealth(float health, boolean dead);
        void onServerSpawn(double x, double y, double z, boolean isRespawn);
        default void onRide(int vehicleEntityId) {}
    }

    private final RemoteWorld world;
    private final Listener listener;
    private final RemotePlayers remotePlayers = new RemotePlayers();
    private final FallingBlocks fallingBlocks = new FallingBlocks();
    private final ItemDrops itemDrops = new ItemDrops();
    private final DebugEntities debugEntities = new DebugEntities();
    private final ClientInventory clientInventory = new ClientInventory();
    private Socket socket;
    private DataOutputStream out;
    private volatile boolean running = false;
    private volatile boolean loggedIn = false;
    private volatile ChunkStream chunkStream;
    private volatile Thread pingThread;
    private final ChunkStream.Sink worldSink = new ChunkStream.Sink() {
        @Override public void chunk(net.openvoxel.engine.world.Chunk prepared) {
            int cx = prepared.getChunkX(), cz = prepared.getChunkZ();
            if (!world.acceptsChunk(cx, cz)) return;
            world.applyPreparedChunk(prepared);
            VoxelEngine eng = VoxelEngine.getEngine();
            if (eng != null && eng.getWorld() == world && eng.getRenderer() != null)
                eng.getRenderer().onChunkData(cx, cz);
        }
        @Override public void block(int x, int y, int z, long state) {
            if (world.applyBlockUpdate(x, y, z, state)) {
                VoxelEngine eng = VoxelEngine.getEngine();
                if (eng != null && eng.getWorld() == world && eng.getRenderer() != null)
                    eng.getRenderer().invalidateBlock(x, y, z);
            }
        }
    };
    private final AtomicLong bytesIn = new AtomicLong();
    private final AtomicLong bytesOut = new AtomicLong();
    private final AtomicLong framesIn = new AtomicLong();
    private final AtomicLong framesOut = new AtomicLong();
    private volatile long lastBytesIn, lastBytesOut;
    private volatile float downKbPerSec, upKbPerSec;
    private volatile long lastRateSample;
    private volatile float pingMs = -1f;
    private DebugInfo.Provider debugProvider;

    public NetClient(RemoteWorld world, Listener listener) {
        this.world = world;
        this.listener = listener;
    }

    public RemotePlayers getRemotePlayers() { return remotePlayers; }
    public FallingBlocks getFallingBlocks() { return fallingBlocks; }
    public ItemDrops getItemDrops() { return itemDrops; }
    public DebugEntities getDebugEntities() { return debugEntities; }
    public ClientInventory getClientInventory() { return clientInventory; }

    public void connect(String host, int port, SessionInfo session, String serverId) throws IOException {
        try {
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), 5000);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(8000);
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 64 * 1024));
            out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 16 * 1024));

            HelloPacket hello = new HelloPacket();
            hello.version = net.openvoxel.engine.EngineVersion.get();
            hello.username = session.username != null ? session.username : "Player";
            hello.uuid = session.uuid != null ? session.uuid : "";
            hello.token = session.token != null ? session.token : "";
            hello.serverId = serverId;
            Protocol.writeFrame(out, Packets.encode(hello));

            byte[] resp = Protocol.readFrame(in);
            if (resp == null) throw new IOException("server closed during handshake");
            int id = resp[0] & 0xff;
            if (id == Protocol.KICK) {
                throw new IOException("kicked: " + ((KickPacket) Packets.decode(resp)).reason);
            }
            if (id != Protocol.HELLO_ACK) throw new IOException("unexpected handshake response " + id);

            HelloAckPacket ack = (HelloAckPacket) Packets.decode(resp);
            double sx = ack.spawnX, sy = ack.spawnY, sz = ack.spawnZ;
            if (!ack.accepted) throw new IOException("login rejected");
            world.setServerSeed(ack.seed);
            float health = ack.health;
            if (ack.viewDistanceCap != 0) {
                net.openvoxel.engine.VoxelEngine.getEngine()
                        .setServerViewDistanceCap(ack.viewDistanceCap);
            }

            Protocol.writeFrame(out, Packets.encode(new HelloConfirmPacket()));
            loggedIn = true;

            running = true;
            net.openvoxel.engine.particles.Weather.set(Protocol.WEATHER_CLEAR);
            net.openvoxel.engine.rendering.SkyState.reset();
            VoxelEngine.getEngine().applyRenderDistance();
            socket.setSoTimeout(0);
            chunkStream = new ChunkStream(error -> {
                System.err.println("[net] " + error.getMessage());
                closeSocket(); // wake the socket reader and trigger its normal cleanup
            });
            Thread reader = new Thread(() -> readLoop(in), "net-reader");
            reader.setDaemon(true);
            reader.start();
            startPingThread();

            listener.onWelcome(sx, sy, sz, health);
        } catch (IOException | RuntimeException e) {
            running = loggedIn = false;
            stopStream();
            closeSocket();
            throw e;
        }
    }

    private void readLoop(DataInputStream in) {
        try {
            while (running) {
                byte[] frame = Protocol.readFrame(in);
                if (frame == null) break;
                if (frame.length == 0) throw new IOException("empty network frame");
                bytesIn.addAndGet(wireBytes(frame.length));
                framesIn.incrementAndGet();
                if (PACKET_DEBUG) {
                    System.out.println("[pkt] id=0x" + Integer.toHexString(frame[0] & 0xff)
                            + " len=" + frame.length);
                }
                switch (frame[0] & 0xff) {
                    case Protocol.CHUNK:
                    case Protocol.BLOCK_UPDATE: {
                        // Do not inflate, expand palettes or wait on game-thread
                        // publication on the TCP reader. Only the bounded wire
                        // backlog may apply backpressure at extreme saturation.
                        ChunkStream stream = chunkStream;
                        if (stream == null) throw new IOException("world stream unavailable");
                        stream.enqueue(frame);
                        break;
                    }
                    case Protocol.KICK: {
                        String reason = ((KickPacket) Packets.decode(frame)).reason;
                        running = false;
                        listener.onKicked(reason);
                        return;
                    }
                    case Protocol.PONG: {
                        long ts = ((PongPacket) Packets.decode(frame)).timestamp;
                        pingMs = (System.nanoTime() - ts) / 1_000_000f;
                        break;
                    }
                    case Protocol.GAME_MODE: {
                        net.openvoxel.engine.entity.PlayerEntity lp =
                                net.openvoxel.engine.VoxelEngine.getEngine().getLocalPlayer();
                        if (lp != null) lp.gameMode = ((GameModePacket) Packets.decode(frame)).mode;
                        break;
                    }
                    case Protocol.WEATHER: {
                        net.openvoxel.engine.particles.Weather.set(
                                ((WeatherPacket) Packets.decode(frame)).weather);
                        break;
                    }
                    case Protocol.TIME: {
                        net.openvoxel.engine.rendering.SkyState.sync(
                                ((TimePacket) Packets.decode(frame)).worldTicks);
                        break;
                    }
                    case Protocol.CLOUDS: {
                        net.openvoxel.engine.rendering.SkyState.setClouds(
                                ((CloudsPacket) Packets.decode(frame)).cover);
                        break;
                    }
                    case Protocol.PLAYER_JOIN: {
                        PlayerJoinPacket jp = (PlayerJoinPacket) Packets.decode(frame);
                        String uuid = jp.uuid, username = jp.username;
                        RemotePlayers.Player p = remotePlayers.add(uuid, username);
                        if (jp.entityId != 0) remotePlayers.bindEntityId(uuid, jp.entityId);
                        SessionInfo s = ClientMain.getSession();
                        if (s != null && s.isLoggedIn() && !p.appearanceLoaded) {
                            AppearanceLoader.loadForAsync(s.authServer, uuid);
                        }
                        System.out.println("[net] player joined: " + username);
                        break;
                    }
                    case Protocol.PLAYER_LEAVE: {
                        String uuid = ((PlayerLeavePacket) Packets.decode(frame)).uuid;
                        remotePlayers.remove(uuid);
                        System.out.println("[net] player left: " + uuid);
                        break;
                    }
                    case Protocol.PLAYER_STATE: {
                        PlayerStatePacket p = (PlayerStatePacket) Packets.decode(frame);
                        remotePlayers.updateStateById(p.entityId, p.x, p.y, p.z,
                                (float) p.yawDegrees(), (float) p.pitchDegrees(), p.flags);
                        break;
                    }
                    case Protocol.PLAYER_SWING: {
                        remotePlayers.startSwingById(
                                ((PlayerSwingPacket) Packets.decode(frame)).entityId);
                        break;
                    }
                    case Protocol.CHAT: {
                        ChatPacket p = (ChatPacket) Packets.decode(frame);
                        ChatHud.addLine(p.sender.isEmpty()
                                ? p.message : "<" + p.sender + "> " + p.message);
                        break;
                    }
                    case Protocol.ENTITY_SPAWN: {
                        EntitySpawnPacket p = (EntitySpawnPacket) Packets.decode(frame);
                        if (p.payload instanceof FallingBlockSpawn) {
                            fallingBlocks.onSpawn(p.entityId, p.x, p.y, p.z, p.vx, p.vy, p.vz,
                                    ((FallingBlockSpawn) p.payload).blockState);
                        } else if (p.payload instanceof ItemSpawn) {
                            itemDrops.onSpawn(p.entityId, p.x, p.y, p.z, p.vx, p.vy, p.vz,
                                    ((ItemSpawn) p.payload).stack);
                        } else if (p.payload instanceof DebugSpawn) {
                            debugEntities.onSpawn(p.entityId, p.x, p.y, p.z,
                                    ((DebugSpawn) p.payload).yaw);
                        }
                        break;
                    }
                    case Protocol.ENTITY_VELOCITY: {
                        EntityVelocityPacket p = (EntityVelocityPacket) Packets.decode(frame);
                        fallingBlocks.onVelocity(p.entityId, p.vx, p.vy, p.vz);
                        itemDrops.onVelocity(p.entityId, p.vx, p.vy, p.vz);
                        break;
                    }
                    case Protocol.ENTITY_RIDE: {
                        listener.onRide(((EntityRidePacket) Packets.decode(frame)).vehicleId);
                        break;
                    }
                    case Protocol.ENTITY_REMOVE: {
                        int entityId = ((EntityRemovePacket) Packets.decode(frame)).entityId;
                        fallingBlocks.onRemove(entityId);
                        itemDrops.onRemove(entityId);
                        debugEntities.onRemove(entityId);
                        ClientMain.runOnMainThread(() -> {
                            PlayerEntity me =
                                    VoxelEngine.getEngine().getLocalPlayer();
                            if (me != null && me.getVehicle() != null
                                    && me.getVehicle().entityId == entityId) {
                                me.stopRiding();
                            }
                        });
                        break;
                    }
                    case Protocol.ENTITY_HANDS: {
                        EntityHandsPacket hp = (EntityHandsPacket) Packets.decode(frame);
                        int entityId = hp.entityId;
                        ItemStack mainHand = hp.mainHand;
                        ItemStack offHand = hp.offHand;
                        ClientMain.runOnMainThread(() -> {
                            RemotePlayers.Player p = remotePlayers.getByEntityId(entityId);
                            if (p == null) return;
                            SessionInfo s = ClientMain.getSession();
                            if (s != null && s.uuid != null && s.uuid.equals(p.uuid)) return;
                            p.entity.setMainHand(mainHand);
                            p.entity.setOffHand(offHand);
                        });
                        break;
                    }
                    case Protocol.HEALTH: {
                        HealthPacket p = (HealthPacket) Packets.decode(frame);
                        listener.onHealth(p.health, p.dead);
                        break;
                    }
                    case Protocol.SPAWN: {
                        SpawnPacket p = (SpawnPacket) Packets.decode(frame);
                        listener.onServerSpawn(p.x, p.y, p.z, p.isRespawn());
                        break;
                    }
                    case Protocol.UI_OPEN: {
                        UiOpenPacket p = (UiOpenPacket) Packets.decode(frame);
                        int uiId = p.uiId;
                        String title = cap(p.title, Protocol.UI_MAX_TITLE);
                        int wPct = p.widthPct, hPct = p.heightPct;
                        List<ServerUiScreen.Element> els = new ArrayList<>();
                        for (UiOpenPacket.Element e : p.elements) {
                            if (e.type >= ServerUiScreen.TYPE_LABEL
                                    && e.type <= ServerUiScreen.TYPE_NETWORK_BACKDROP) {
                                ServerUiScreen.Element se = new ServerUiScreen.Element(
                                        e.type,
                                        cap(e.id, Protocol.UI_MAX_ID),
                                        cap(e.text, Protocol.UI_MAX_TEXT),
                                        cap(e.value, Protocol.UI_MAX_TEXT),
                                        cap(e.extra, Protocol.UI_MAX_TEXT),
                                        e.x, e.y, e.w, e.h,
                                        cap(e.windowId, Protocol.UI_MAX_ID),
                                        e.color);
                                se.bgColor = cap(e.bgColor, 16);
                                se.hoverColor = cap(e.hoverColor, 16);
                                se.textScale = Math.max(50, Math.min(250, e.textScale));
                                se.align = Math.max(0, Math.min(2, e.align));
                                se.weight = Math.max(0, Math.min(100, e.weight));
                                se.pad = Math.max(0, Math.min(64, e.pad));
                                se.crossAlign = Math.max(0, Math.min(3, e.crossAlign));
                                els.add(se);
                            }
                        }
                        final int fUiId = uiId;
                        final String fTitle = title;
                        ClientMain.runOnMainThread(() ->
                                ServerUiScreen.open(
                                        VoxelEngine.getEngine().getCamera(),
                                        this, fUiId, fTitle, wPct, hPct, els));
                        break;
                    }
                    case Protocol.UI_ASSET: {
                        UiAssetPacket p = (UiAssetPacket) Packets.decode(frame);
                        if (p.png.length > 0) {
                            UiTextures.put(cap(p.assetId, Protocol.UI_MAX_ID), p.png);
                        }
                        break;
                    }
                    case Protocol.UI_CLOSE: {
                        int uiId = ((UiClosePacket) Packets.decode(frame)).uiId;
                        ClientMain.runOnMainThread(() ->
                                ServerUiScreen.closeFromServer(uiId));
                        break;
                    }
                    case Protocol.UI_UPDATE: {
                        UiUpdatePacket p = (UiUpdatePacket) Packets.decode(frame);
                        int uiId = p.uiId;
                        String elementId = cap(p.elementId, Protocol.UI_MAX_ID);
                        String text = p.text == null ? null : cap(p.text, Protocol.UI_MAX_TEXT);
                        String value = p.value == null ? null : cap(p.value, Protocol.UI_MAX_TEXT);
                        ClientMain.runOnMainThread(() ->
                                ServerUiScreen.updateFromServer(
                                        uiId, elementId, text, value));
                        break;
                    }
                    case Protocol.ASSET: {
                        AssetPacket p = (AssetPacket) Packets.decode(frame);
                        String path = p.path;
                        byte[] bytes = p.bytes;
                        java.io.File root = Texture.assetCacheRoot();
                        if (root != null && isSafeAssetPath(path)) {
                            java.io.File out = new java.io.File(root,
                                    path.replace('/', java.io.File.separatorChar));
                            out.getParentFile().mkdirs();
                            java.nio.file.Files.write(out.toPath(), bytes);
                        }
                        break;
                    }
                    case Protocol.ITEM_REGISTRY: {
                        ItemRegistryPacket p = (ItemRegistryPacket) Packets.decode(frame);
                        Material.applySyncedRegistry(p.defs);
                        System.out.println("[items] server registry applied: "
                                + p.defs.size() + " custom materials");
                        break;
                    }
                    case Protocol.BLOCK_REGISTRY: {
                        net.openvoxel.engine.net.packet.BlockRegistryPacket p =
                                (net.openvoxel.engine.net.packet.BlockRegistryPacket)
                                        Packets.decode(frame);
                        net.openvoxel.engine.world.block.BlockRegistry.applySynced(p.defs);
                        System.out.println("[blocks] server registry applied: "
                                + p.defs.size() + " custom blocks");
                        break;
                    }
                    case Protocol.RECIPE_SYNC: {
                        RecipeSyncPacket p = (RecipeSyncPacket) Packets.decode(frame);
                        net.openvoxel.client.ClientRecipes.applySync(p.recipes);
                        System.out.println("[crafting] recipe book applied: "
                                + p.recipes.size() + " recipes");
                        break;
                    }
                    case Protocol.CRAFT_RESULT: {
                        CraftResultPacket p = (CraftResultPacket) Packets.decode(frame);
                        ClientMain.runOnMainThread(() ->
                                net.openvoxel.client.ClientRecipes.fireCraftResult(
                                        p.recipeId, p.ok, p.message));
                        break;
                    }
                    case Protocol.INVENTORY_SYNC: {
                        InventorySyncPacket p = (InventorySyncPacket) Packets.decode(frame);
                        int windowId = p.windowId;
                        boolean full = p.full;
                        int[] slots = p.slots;
                        ItemStack[] stacks = p.stacks;
                        int hotbarSelection = p.hotbarSelection;
                        ClientMain.runOnMainThread(() ->
                                clientInventory.applySync(windowId, full, slots, stacks,
                                        hotbarSelection));
                        break;
                    }
                    case Protocol.CONTAINER_OPEN: {
                        ContainerOpenPacket p = (ContainerOpenPacket) Packets.decode(frame);
                        int windowId = p.windowId;
                        String title = cap(p.title, Protocol.UI_MAX_TITLE);
                        int size = p.size;
                        System.out.println("[net] container opened: \"" + title
                                + "\" (window " + windowId + ", " + size + " slots)");
                        ClientMain.runOnMainThread(() ->
                                clientInventory.openContainer(windowId, title, size));
                        break;
                    }
                    case Protocol.CONTAINER_CLOSE: {
                        int windowId = ((ContainerClosePacket) Packets.decode(frame)).windowId;
                        ClientMain.runOnMainThread(() ->
                                clientInventory.closeContainer(windowId));
                        break;
                    }
                    case Protocol.PARTICLE: {
                        ParticlePacket p = (ParticlePacket) Packets.decode(frame);
                        net.openvoxel.engine.particles.ParticleEngine.spawnDirect(
                                p.style, p.x, p.y, p.z, p.count, p.color,
                                p.vx, p.vy, p.vz, p.sizeScale);
                        break;
                    }
                    default: break;
                }
            }
        } catch (IOException e) {
            System.out.println("[net] connection lost: " + e.getMessage());
        } finally {
            running = loggedIn = false;
            stopStream();
            closeSocket();
            ClientMain.runOnMainThread(UiTextures::clearAll);
            ClientMain.runOnMainThread(ServerUiScreen::clearWindowCache);
            ClientMain.runOnMainThread(clientInventory::reset);
            listener.onDisconnected();
        }
    }

    public void applyPendingEdits() {
        ChunkStream stream = chunkStream;
        // Prepared sections publish cheaply. Still bound the main-thread work
        // (including lighting/mesh invalidations and block update effects).
        if (running && stream != null) stream.drain(worldSink, 64, 2_000_000L);
    }

    private void startPingThread() {
        Thread t = new Thread(() -> {
            try {
                while (running) {
                    sendPing();
                    Thread.sleep(1000L);
                }
            } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }, "net-ping");
        t.setDaemon(true);
        pingThread = t;
        t.start();
    }

    private void stopStream() {
        ChunkStream stream = chunkStream;
        if (stream != null) stream.close();
        Thread ping = pingThread;
        if (ping != null) ping.interrupt();
    }

    private static long wireBytes(int length) {
        return length + 5L * Math.max(1, (length + Protocol.CHUNK_SIZE - 1) / Protocol.CHUNK_SIZE);
    }

    public void sendSetBlock(int x, int y, int z, long state) {
        SetBlockPacket p = new SetBlockPacket();
        p.x = x; p.y = y; p.z = z; p.state = state;
        send(p);
    }

    public void sendChat(String message) {
        send(ChatPacket.toServer(message));
    }

    public void sendRenderDistance(int distance) {
        SetRenderDistancePacket p = new SetRenderDistancePacket();
        p.distance = distance;
        send(p);
    }

    public void sendRespawn() {
        send(new RespawnPacket());
    }

    public void sendPlayerPos(double x, double y, double z, float yawDeg, float pitchDeg,
                              int poseFlags) {
        PlayerPosPacket p = new PlayerPosPacket();
        p.x = (float) x; p.y = (float) y; p.z = (float) z;
        p.yawWire = Protocol.yawToWire(yawDeg);
        p.pitchWire = Protocol.pitchToWire(pitchDeg);
        p.poseFlags = poseFlags;
        send(p);
    }

    public void sendSwing() {
        send(new PlayerSwingPacket());
    }

    public void sendCreativeSetHeld(int blockTypeId) {
        CreativeSetHeldPacket p = new CreativeSetHeldPacket();
        p.blockTypeId = blockTypeId;
        send(p);
    }

    public void sendPickBlock(int blockTypeId) {
        net.openvoxel.engine.net.packet.PickBlockPacket p =
                new net.openvoxel.engine.net.packet.PickBlockPacket();
        p.blockTypeId = blockTypeId;
        send(p);
    }

    private static boolean isSafeAssetPath(String path) {
        if (path.isEmpty() || path.contains("..") || path.indexOf(92) >= 0
                || path.contains(":")) return false;
        return !path.startsWith("/") && !path.startsWith("~");
    }

    public void sendDismount() {
        send(new EntityRidePacket());
    }

    public void sendSlotClick(int windowId, int slotId, int action) {
        SlotClickPacket p = new SlotClickPacket();
        p.windowId = windowId; p.slotId = slotId; p.action = action;
        send(p);
    }

    public void sendOpenContainer(int x, int y, int z) {
        OpenContainerPacket p = new OpenContainerPacket();
        p.x = x; p.y = y; p.z = z;
        send(p);
    }

    public void sendContainerClose(int windowId) {
        ContainerClosePacket p = new ContainerClosePacket();
        p.windowId = windowId;
        send(p);
    }

    public void sendCraftRequest(String recipeId) {
        CraftRequestPacket p = new CraftRequestPacket();
        p.recipeId = recipeId == null ? "" : recipeId;
        send(p);
    }

    private void send(Packet p) {
        try {
            send(Packets.encode(p));
        } catch (IOException e) {
            System.out.println("[net] encode failed (dropping packet): " + e.getMessage());
        }
    }

    private void send(byte[] frame) {
        if (!loggedIn) return;
        bytesOut.addAndGet(wireBytes(frame.length));
        framesOut.incrementAndGet();
        try { Protocol.writeFrame(out, frame); } catch (IOException e) {
            System.out.println("[net] send failed (dropping edit): " + e.getMessage());
        }
    }

    private static String cap(String s, int max) {
        return s == null ? "" : s.length() <= max ? s : s.substring(0, max);
    }

    public void sendUiEvent(int uiId, String elementId, String action, String value) {
        UiEventPacket p = new UiEventPacket();
        p.uiId = uiId;
        p.elementId = cap(elementId, Protocol.UI_MAX_ID);
        p.action = cap(action, 16);
        p.value = cap(value, Protocol.UI_MAX_TEXT);
        send(p);
    }

    public void disconnect() {
        running = loggedIn = false;
        closeSocket();
        stopStream();
        remotePlayers.detachWorld();
        debugEntities.detachWorld();
        clientInventory.reset();
        net.openvoxel.client.ClientRecipes.reset();
        if (debugProvider != null) {
            DebugInfo.unregister(debugProvider);
            debugProvider = null;
        }
    }

    private void closeSocket() {
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
    }

    public boolean isRunning() { return running; }

    public void sendPing() {
        DataOutputStream target = out;
        if (!running || target == null) return;
        synchronized (target) {
            if (!running) return;
            PingPacket p = new PingPacket();
            p.timestamp = System.nanoTime();
            send(p);
        }
    }

    private void sampleRates() {
        long now = System.nanoTime();
        long dt = now - lastRateSample;
        if (dt < 100_000_000L) return;
        long bi = bytesIn.get(), bo = bytesOut.get();
        downKbPerSec = (bi - lastBytesIn) * 1000f / (dt / 1_000_000f) / 1024f;
        upKbPerSec = (bo - lastBytesOut) * 1000f / (dt / 1_000_000f) / 1024f;
        lastBytesIn = bi; lastBytesOut = bo;
        lastRateSample = now;
    }

    public void registerDebugInfo() {
        if (debugProvider != null) DebugInfo.unregister(debugProvider);
        debugProvider = out -> {
            sampleRates();
            out.add("Network:");
            out.add(String.format("  ping: %s   down: %.1f KB/s   up: %.1f KB/s",
                    pingMs >= 0 ? String.format("%.0f ms", pingMs) : "n/a",
                    downKbPerSec, upKbPerSec));
            out.add(String.format("  total: %s in / %s out (%d / %d frames)",
                    humanBytes(bytesIn.get()), humanBytes(bytesOut.get()),
                    framesIn.get(), framesOut.get()));
            ChunkStream stream = chunkStream;
            if (stream != null) out.add("  " + stream.stats());
        };
        DebugInfo.register(debugProvider);
    }

    private static String humanBytes(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format("%.1f KB", b / 1024f);
        return String.format("%.2f MB", b / 1048576f);
    }
}
