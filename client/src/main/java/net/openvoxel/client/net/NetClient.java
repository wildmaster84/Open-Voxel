package net.openvoxel.client.net;

import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.client.ClientMain;
import net.openvoxel.client.ServerUiScreen;
import net.openvoxel.client.SessionInfo;
import net.openvoxel.client.UiTextures;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.Inflater;
import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.entity.PlayerEntity;
import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.item.Material;
import net.openvoxel.engine.net.ChunkCodec;
import net.openvoxel.engine.net.packet.*;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.ui.ChatHud;
import net.openvoxel.engine.ui.DebugInfo;

/**
 * Client end of the Open-Voxel protocol. Connects, authenticates (HELLO),
 * receives chunks into a RemoteWorld, forwards block edits and position.
 *
 * Callbacks: onWelcome fires on the thread that called connect() (it does GL
 * setup, so it must run where the GL context is current — the main thread).
 * onKicked / onDisconnected fire on the reader thread; world mutation is
 * queued here and applied on the render thread via the engine's tick hook.
 */
public class NetClient {
    /** -Dopenvoxel.netdebug=true: log every inbound packet id+len. */
    public static final boolean PACKET_DEBUG =
            Boolean.getBoolean("openvoxel.netdebug");

    public interface Listener {
        /** health: the player's saved health (server entity store); 20 for
         *  old servers and fresh spawns. */
        void onWelcome(double spawnX, double spawnY, double spawnZ, float health);
        void onKicked(String reason);
        void onDisconnected();
        /** v6: server-authoritative health/death push. */
        void onHealth(float health, boolean dead);
        /** v6: server force-position. isRespawn = reset spawn point too. */
        void onServerSpawn(double x, double y, double z, boolean isRespawn);
        /** Server pushed a mount (vehicleId > 0) or confirmed a dismount (0).
         *  Default no-op: debug harnesses don't care about riding. */
        default void onRide(int vehicleEntityId) {}
    }

    private final RemoteWorld world;
    private final Listener listener;
    private final RemotePlayers remotePlayers = new RemotePlayers();
    private final FallingBlocks fallingBlocks = new FallingBlocks();
    private final ItemDrops itemDrops = new ItemDrops();
    private final ClientInventory clientInventory = new ClientInventory();
    private Socket socket;
    private DataOutputStream out;
    private volatile boolean running = false;
    /** v15 login state machine: false until the server accepts our
     *  HELLO_CONFIRM (pre-login complete). send() refuses everything
     *  while false — the client structurally cannot send before login. */
    private volatile boolean loggedIn = false;
    /** Net -> render thread handoff: applied once per game tick, so the
     *  mesher never sees a chunk mid-mutation. */
    private final Queue<Runnable> pendingWorldEdits = new ConcurrentLinkedQueue<>();
    // ---- stats (F3 overlay) ----
    private final AtomicLong bytesIn = new AtomicLong();
    private final AtomicLong bytesOut = new AtomicLong();
    private final AtomicLong framesIn = new AtomicLong();
    private final AtomicLong framesOut = new AtomicLong();
    private volatile long lastBytesIn, lastBytesOut;
    private volatile float downKbPerSec, upKbPerSec;
    private volatile long lastRateSample;
    /** Round-trip of the last PING->PONG, ms (-1 = none yet). */
    private volatile float pingMs = -1f;
    /** F3 network section; registered on join, unregistered on disconnect. */
    private DebugInfo.Provider debugProvider;

    public NetClient(RemoteWorld world, Listener listener) {
        this.world = world;
        this.listener = listener;
    }

    /** Remote player tracking/rendering (join/leave/state packets). */
    public RemotePlayers getRemotePlayers() { return remotePlayers; }
    public FallingBlocks getFallingBlocks() { return fallingBlocks; }
    public ItemDrops getItemDrops() { return itemDrops; }
    /** Server-authoritative inventory mirror (v10): window state + syncs. */
    public ClientInventory getClientInventory() { return clientInventory; }

    /** Connects and performs the HELLO handshake. Blocks until HELLO_ACK or failure. */
    public void connect(String host, int port, SessionInfo session, String serverId) throws IOException {
        try {
            socket = new Socket();
            // connect() runs on the render thread (UI click): bound the
            // blocking connect so a filtered host can't freeze the game.
            socket.connect(new InetSocketAddress(host, port), 5000);
            socket.setTcpNoDelay(true);
            // Bound the handshake reads too: a host that accepts but never
            // answers must fail in seconds, not hang the join forever.
            // Cleared before the reader starts (steady-state reads block).
            socket.setSoTimeout(8000);
            DataInputStream in = new DataInputStream(socket.getInputStream());
            out = new DataOutputStream(socket.getOutputStream());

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
            // Seed was appended to HELLO_ACK after spawnZ; older servers don't
            // send it. EOF on readLong is not fatal — seed just stays 0.
            world.setServerSeed(ack.seed);
            // Health was appended after the seed (entity persistence); older
            // servers don't send it — default full.
            float health = ack.health;
            // Server view-distance cap (appended after health; EOF-tolerant).
            // The client's render-distance setting is clamped to this.
            if (ack.viewDistanceCap != 0) {
                net.openvoxel.engine.VoxelEngine.getEngine()
                        .setServerViewDistanceCap(ack.viewDistanceCap);
            }

            // v15 login state machine, step 3: pre-login ENDS here. The
            // confirm is written raw (send() still refuses frames), then
            // loggedIn flips — from this point (and only this point) the
            // client may transmit. The server mirrors the state: it sends
            // nothing but HELLO_ACK until it sees this confirm.
            Protocol.writeFrame(out, Packets.encode(new HelloConfirmPacket()));
            loggedIn = true;

            running = true;
            // Fresh connection: don't carry the last server's weather over
            // (the new server pushes its own within ~2 s of spawning).
            net.openvoxel.engine.particles.Weather.set(Protocol.WEATHER_CLEAR);
            net.openvoxel.engine.rendering.SkyState.reset();
            // The render-distance listener fired during setServerViewDistanceCap
            // above, but send() drops frames pre-running. Re-apply now that the
            // connection is live so the server learns our distance immediately.
            VoxelEngine.getEngine().applyRenderDistance();
            socket.setSoTimeout(0); // handshake done; steady-state reads block
            Thread reader = new Thread(() -> readLoop(in), "net-reader");
            reader.setDaemon(true);
            reader.start();

            listener.onWelcome(sx, sy, sz, health);
        } catch (IOException | RuntimeException e) {
            // Handshake failed: don't leak the socket.
            closeSocket();
            throw e;
        }
    }

    private void readLoop(DataInputStream in) {
        try {
            while (running) {
                byte[] frame = Protocol.readFrame(in);
                if (frame == null) break;
                bytesIn.addAndGet(frame.length + 4);
                framesIn.incrementAndGet();
                if (PACKET_DEBUG) {
                    System.out.println("[pkt] id=0x" + Integer.toHexString(frame[0] & 0xff)
                            + " len=" + frame.length);
                }
                switch (frame[0] & 0xff) {
                    case Protocol.CHUNK: {
                        ChunkPacket p = (ChunkPacket) Packets.decode(frame);
                        int cx = p.chunkX, cz = p.chunkZ;
                        // Backpressure: don't let decode outrun the render
                        // thread's apply loop. Every queued chunk parks a 1 MB
                        // states array in the backlog; an unbounded join burst
                        // (~289 chunks over loopback in <50 ms) holds them all
                        // live at once, so the codec pool can't recycle them
                        // and the join burst costs ~290 MB of garbage. Parking
                        // here caps the backlog at 32; the server simply
                        // buffers in TCP. Chunk packets only — block updates
                        // and chat are never delayed by this.
                        while (pendingWorldEdits.size() > 32) {
                            try { Thread.sleep(1); }
                            catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                        }
                        long[] states = inflateStates(p.compressed, p.rawLength);
                        pendingWorldEdits.add(() -> {
                            world.applyChunkData(cx, cz, states);
                            world.getChunk(cx, cz).bumpBlockVersion(); // remesh via version guard
                            // Schedule a rebuild if the renderer is already up
                            // (guard for packets racing enterWorld).
                            VoxelEngine eng = VoxelEngine.getEngine();
                            if (eng != null && eng.getRenderer() != null) {
                                eng.getRenderer().invalidateChunk(cx, cz, false);
                            }
                        });
                        break;
                    }
                    case Protocol.BLOCK_UPDATE: {
                        BlockUpdatePacket p = (BlockUpdatePacket) Packets.decode(frame);
                        int x = p.x, y = p.y, z = p.z;
                        long state = p.state;
                        pendingWorldEdits.add(() -> {
                            // Only remesh when the state actually changed —
                            // our own prediction already applied and remeshed.
                            if (world.applyBlockUpdate(x, y, z, state)) {
                                VoxelEngine eng = VoxelEngine.getEngine();
                                if (eng != null && eng.getRenderer() != null) {
                                    eng.getRenderer().invalidateBlock(x, y, z);
                                }
                            }
                        });
                        break;
                    }
                    case Protocol.KICK: {
                        String reason = ((KickPacket) Packets.decode(frame)).reason;
                        running = false;
                        listener.onKicked(reason);
                        return;
                    }
                    case Protocol.PONG: {
                        // In-game RTT probe reply: server echoes our timestamp.
                        long ts = ((PongPacket) Packets.decode(frame)).timestamp;
                        pingMs = (System.nanoTime() - ts) / 1_000_000f;
                        break;
                    }
                    case Protocol.GAME_MODE: {
                        // Authoritative per-player game mode. The client
                        // only reads it (E palette gate); the server enforces
                        // the real rule on CREATIVE_SET_HELD.
                        net.openvoxel.engine.entity.PlayerEntity lp =
                                net.openvoxel.engine.VoxelEngine.getEngine().getLocalPlayer();
                        if (lp != null) lp.gameMode = ((GameModePacket) Packets.decode(frame)).mode;
                        break;
                    }
                    case Protocol.WEATHER: {
                        // Authoritative weather for this player (the server
                        // picks the form from the local biome). Rendering is
                        // a local particle column — no per-particle traffic.
                        net.openvoxel.engine.particles.Weather.set(
                                ((WeatherPacket) Packets.decode(frame)).weather);
                        break;
                    }
                    case Protocol.TIME: {
                        // Authoritative world clock (20 tps, 24000/day). The
                        // client advances locally between pushes so sun/moon
                        // phase is smooth and identical for every player.
                        net.openvoxel.engine.rendering.SkyState.sync(
                                ((TimePacket) Packets.decode(frame)).worldTicks);
                        break;
                    }
                    case Protocol.CLOUDS: {
                        // Sky cloud cover 0..255 — drives the cloud layer
                        // and overcast sky dimming. Eased client-side.
                        net.openvoxel.engine.rendering.SkyState.setClouds(
                                ((CloudsPacket) Packets.decode(frame)).cover);
                        break;
                    }
                    case Protocol.PLAYER_JOIN: {
                        PlayerJoinPacket jp = (PlayerJoinPacket) Packets.decode(frame);
                        String uuid = jp.uuid, username = jp.username;
                        RemotePlayers.Player p = remotePlayers.add(uuid, username);
                        // Servers that broadcast ENTITY_HANDS append the
                        // server-side entity id here; older servers don't —
                        // EOF is fine (hands just never resolve).
                        if (jp.entityId != 0) remotePlayers.bindEntityId(uuid, jp.entityId);
                        // Fetch their appearance (skin + model) from the auth
                        // server; applies on the render thread when ready.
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
                        // Net-reader thread -> ChatHud.addLine is thread-safe;
                        // render picks the line up next frame.
                        ChatHud.addLine(p.sender.isEmpty()
                                ? p.message : "<" + p.sender + "> " + p.message);
                        break;
                    }
                    case Protocol.ENTITY_SPAWN: {
                        // The type-specific tail is resolved by the packet's
                        // payload sub-registry, so no if-chain over types.
                        EntitySpawnPacket p = (EntitySpawnPacket) Packets.decode(frame);
                        if (p.payload instanceof FallingBlockSpawn) {
                            fallingBlocks.onSpawn(p.entityId, p.x, p.y, p.z, p.vx, p.vy, p.vz,
                                    ((FallingBlockSpawn) p.payload).blockState);
                        } else if (p.payload instanceof ItemSpawn) {
                            itemDrops.onSpawn(p.entityId, p.x, p.y, p.z, p.vx, p.vy, p.vz,
                                    ((ItemSpawn) p.payload).stack);
                        }
                        break;
                    }
                    case Protocol.ENTITY_VELOCITY: {
                        EntityVelocityPacket p = (EntityVelocityPacket) Packets.decode(frame);
                        fallingBlocks.onVelocity(p.entityId, p.vx, p.vy, p.vz);
                        itemDrops.onVelocity(p.entityId, p.vx, p.vy, p.vz); // no-op unless tracked
                        break;
                    }
                    case Protocol.ENTITY_RIDE: {
                        listener.onRide(((EntityRidePacket) Packets.decode(frame)).vehicleId);
                        break;
                    }
                    case Protocol.ENTITY_REMOVE: {
                        int entityId = ((EntityRemovePacket) Packets.decode(frame)).entityId;
                        fallingBlocks.onRemove(entityId);
                        itemDrops.onRemove(entityId); // pickup/merge/despawn
                        // Our ride despawned under us: drop to standing.
                        // PlayerEntity is render-thread state — hop threads
                        // like the onRide path instead of touching it here.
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
                        // Server pushed a remote player's held items (main +
                        // off hand). Parse here, apply on the main thread —
                        // PlayerEntity fields are render-thread state. Our own
                        // hands arrive via window-0 sync instead, so a frame
                        // resolving to the local player is ignored.
                        EntityHandsPacket hp = (EntityHandsPacket) Packets.decode(frame);
                        int entityId = hp.entityId;
                        ItemStack mainHand = hp.mainHand;
                        ItemStack offHand = hp.offHand;
                        ClientMain.runOnMainThread(() -> {
                            RemotePlayers.Player p = remotePlayers.getByEntityId(entityId);
                            if (p == null) return; // unknown/gone — drop it
                            // Self: the remote table can carry our uuid
                            // (server echoed our join) — identity is the
                            // uuid, like AppearanceLoader's check.
                            SessionInfo s = ClientMain.getSession();
                            if (s != null && s.uuid != null && s.uuid.equals(p.uuid)) return;
                            p.entity.setMainHand(mainHand);
                            p.entity.setOffHand(offHand);
                        });
                        break;
                    }
                    case Protocol.HEALTH: {
                        // Server-authoritative health/death push (v6).
                        HealthPacket p = (HealthPacket) Packets.decode(frame);
                        listener.onHealth(p.health, p.dead);
                        break;
                    }
                    case Protocol.SPAWN: {
                        // Server force-positioned us (respawn).
                        SpawnPacket p = (SpawnPacket) Packets.decode(frame);
                        listener.onServerSpawn(p.x, p.y, p.z, p.isRespawn());
                        break;
                    }
                    case Protocol.UI_OPEN: {
                        // Server-driven declarative UI (v9). Everything is
                        // capped and unknown types dropped -- the server
                        // sends data, never layout logic.
                        UiOpenPacket p = (UiOpenPacket) Packets.decode(frame);
                        int uiId = p.uiId;
                        String title = cap(p.title, Protocol.UI_MAX_TITLE);
                        int wPct = p.widthPct, hPct = p.heightPct;
                        List<ServerUiScreen.Element> els = new ArrayList<>();
                        for (UiOpenPacket.Element e : p.elements) {
                            if (e.type >= ServerUiScreen.TYPE_LABEL
                                    && e.type <= ServerUiScreen.TYPE_WINDOW) {
                                els.add(new ServerUiScreen.Element(
                                        e.type,
                                        cap(e.id, Protocol.UI_MAX_ID),
                                        cap(e.text, Protocol.UI_MAX_TEXT),
                                        cap(e.value, Protocol.UI_MAX_TEXT),
                                        cap(e.extra, Protocol.UI_MAX_TEXT),
                                        e.x, e.y, e.w, e.h,
                                        cap(e.windowId, Protocol.UI_MAX_ID),
                                        e.color));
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
                        // Server-pushed image asset (bounded PNG). Decoded
                        // into the texture cache; over-cap dropped.
                        UiAssetPacket p = (UiAssetPacket) Packets.decode(frame);
                        // Over-cap payloads arrive as an empty array.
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
                        // Server-pushed plugin asset (v14): write to the
                        // disk cache; Texture resolves cache-first, so the
                        // file must simply exist before first render.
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
                        // Server-owned item registry (v12): custom materials
                        // arrive at join, before any stack-bearing packet.
                        // Parsed fully, then applied atomically — the push
                        // REPLACES the previous session's set (switching
                        // servers must not collide with stale local ids).
                        ItemRegistryPacket p = (ItemRegistryPacket) Packets.decode(frame);
                        Material.applySyncedRegistry(p.defs);
                        System.out.println("[items] server registry applied: "
                                + p.defs.size() + " custom materials");
                        break;
                    }
                    case Protocol.INVENTORY_SYNC: {
                        // Server-authoritative inventory push (v10). Parsed on
                        // the reader, applied on the render thread — the local
                        // PlayerEntity and the container mirror are game state
                        // and may only be touched where the UI reads them.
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
                        // Server opened a container window (v10). Phase 6
                        // builds the UI from the listener hook; for now the
                        // slot mirror is all that consumes this.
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
                        // Plugin-driven effect: exact spawn, rendered by the
                        // particle engine on the render thread (thread-safe
                        // queue — we're on the net thread here).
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
            running = false;
            ClientMain.runOnMainThread(UiTextures::clearAll);
            ClientMain.runOnMainThread(ServerUiScreen::clearWindowCache);
            // Open window/cursor state belongs to this session — don't let
            // it leak into the next join.
            ClientMain.runOnMainThread(clientInventory::reset);
            listener.onDisconnected();
        }
    }

    /** Called from the engine's world tick (render thread): applies queued
     *  chunk data and block updates so world mutation stays single-threaded. */
    public void applyPendingEdits() {
        for (Runnable edit = pendingWorldEdits.poll(); edit != null; edit = pendingWorldEdits.poll()) {
            edit.run();
        }
    }

    /** Per-thread inflater + inflate buffer. inflateStates runs only on the
     *  net-reader thread (one per connection); ThreadLocal keeps the reuse
     *  safe even if that ever changes. Never end()ed: the JDK 9+ cleaner
     *  frees the native inflater once the thread dies and the ThreadLocal
     *  becomes unreachable. */
    private static final ThreadLocal<Inflater> INFLATER = ThreadLocal.withInitial(Inflater::new);

    /** Largest rawLen the per-thread buffer is allowed to grow to: the
     *  biggest legit payload is the RAW format (1 + 131072*8 bytes); a
     *  hostile/buggy server advertising more gets a one-off allocation
     *  instead of pinning a giant buffer per thread forever. */
    private static final int RAW_BUF_MAX = (1 << 20) + 1024;

    private static final ThreadLocal<byte[]> RAW_BUF = ThreadLocal.withInitial(() -> new byte[0]);

    private static long[] inflateStates(byte[] comp, int rawLen) throws IOException {
        // NOTE: Inflater stays in a ThreadLocal and is reset() per chunk —
        // no end() per use (native memory is reclaimed by the cleaner on
        // thread death), and no try-with-resources: Inflater only became
        // AutoCloseable in JDK 12; the launcher ships jre-11 and TW-R would
        // compile (against a newer javac API) then NoSuchMethodError at
        // runtime.
        byte[] raw;
        if (rawLen > 0 && rawLen <= RAW_BUF_MAX) {
            raw = RAW_BUF.get();
            if (raw.length < rawLen) {
                raw = new byte[rawLen];
                RAW_BUF.set(raw);
            }
        } else {
            raw = new byte[rawLen]; // oversized/invalid: don't grow the cache
        }
        Inflater inf = INFLATER.get();
        inf.reset();
        try {
            inf.setInput(comp);
            int got = inf.inflate(raw);
            if (got != rawLen) throw new IOException("short chunk inflate: " + got + "/" + rawLen);
        } catch (java.util.zip.DataFormatException e) {
            throw new IOException("bad chunk data: " + e.getMessage());
        }
        try {
            // raw may be LONGER than rawLen (grown to the max seen so far) —
            // fine: ChunkCodec.decode only lower-bounds on payload.length
            // and reads exactly the encoded structure, never past it.
            return ChunkCodec.decode(raw);
        } catch (IllegalArgumentException e) {
            throw new IOException("bad chunk payload: " + e.getMessage());
        }
    }

    public void sendSetBlock(int x, int y, int z, long state) {
        SetBlockPacket p = new SetBlockPacket();
        p.x = x; p.y = y; p.z = z; p.state = state;
        send(p);
    }

    public void sendChat(String message) {
        send(ChatPacket.toServer(message));
    }

    /** Client's effective render distance — the server streams and prunes
     *  chunks by this so its sentChunks set stays in lockstep with what
     *  this client actually holds. Sent on join and on every live change. */
    public void sendRenderDistance(int distance) {
        SetRenderDistancePacket p = new SetRenderDistancePacket();
        p.distance = distance;
        send(p);
    }

    /** Death-screen respawn request (v6): server answers with SPAWN + HEALTH. */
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

    /** Interact (attack/use) arm swing — relayed to other players. */
    public void sendSwing() {
        send(new PlayerSwingPacket());
    }

    /** Creative palette pick: ask the server to put this block in the main
     *  hand (v11). The INV sync applies it; nothing is granted locally. */
    public void sendCreativeSetHeld(int blockTypeId) {
        CreativeSetHeldPacket p = new CreativeSetHeldPacket();
        p.blockTypeId = blockTypeId;
        send(p);
    }

    /** Rejects absolute paths and traversal before an ASSET packet is
     *  written into the client cache. */
    private static boolean isSafeAssetPath(String path) {
        if (path.isEmpty() || path.contains("..") || path.indexOf(92) >= 0
                || path.contains(":")) return false;
        return !path.startsWith("/") && !path.startsWith("~");
    }

    /** Sneak while riding/sitting: ask the server to stand us up (v8).
     *  The server confirms with ENTITY_RIDE(0) — position stays locked
     *  until then. */
    public void sendDismount() {
        send(new EntityRidePacket());
    }

    /** Inventory click (v10): window 0 = player inventory, &gt;0 = the open
     *  container. action is a Protocol.CLICK_* constant; the server answers
     *  with INVENTORY_SYNC. */
    public void sendSlotClick(int windowId, int slotId, int action) {
        SlotClickPacket p = new SlotClickPacket();
        p.windowId = windowId; p.slotId = slotId; p.action = action;
        send(p);
    }

    /** Ask the server to open the container block at (x, y, z) (v10). The
     *  server answers with CONTAINER_OPEN + INVENTORY_SYNC, or nothing. */
    public void sendOpenContainer(int x, int y, int z) {
        OpenContainerPacket p = new OpenContainerPacket();
        p.x = x; p.y = y; p.z = z;
        send(p);
    }

    /** Close the open container window (v10); the server echoes CONTAINER_CLOSE. */
    public void sendContainerClose(int windowId) {
        ContainerClosePacket p = new ContainerClosePacket();
        p.windowId = windowId;
        send(p);
    }

    /** Encodes a packet object and hands the frame to the wire. */
    private void send(Packet p) {
        try {
            send(Packets.encode(p));
        } catch (IOException e) {
            System.out.println("[net] encode failed (dropping packet): " + e.getMessage());
        }
    }

    private void send(byte[] frame) {
        // v15 login state machine: PRE-LOGIN ends when the server accepts
        // the HELLO_CONFIRM. Until loggedIn flips, send() structurally
        // refuses EVERY frame — the client cannot transmit anything before
        // pre-login completes; the handshake itself writes via writeFrame.
        if (!loggedIn) return;
        bytesOut.addAndGet(frame.length + 4);
        framesOut.incrementAndGet();
        try { Protocol.writeFrame(out, frame); } catch (IOException e) {
            System.out.println("[net] send failed (dropping edit): " + e.getMessage());
        }
    }

    private static String cap(String s, int max) {
        return s == null ? "" : s.length() <= max ? s : s.substring(0, max);
    }

    /** Server-UI interaction report (v9): click / input / close. */
    public void sendUiEvent(int uiId, String elementId, String action, String value) {
        UiEventPacket p = new UiEventPacket();
        p.uiId = uiId;
        p.elementId = cap(elementId, Protocol.UI_MAX_ID);
        p.action = cap(action, 16);
        p.value = cap(value, Protocol.UI_MAX_TEXT);
        send(p);
    }

    public void disconnect() {
        running = false;
        remotePlayers.detachWorld();
        // Render thread (ClientMain.disconnect): safe to clear directly.
        // The reader's finally block queues a second reset — idempotent.
        clientInventory.reset();
        if (debugProvider != null) {
            DebugInfo.unregister(debugProvider);
            debugProvider = null;
        }
        closeSocket();
    }

    private void closeSocket() {
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
    }

    public boolean isRunning() { return running; }

    /** Sends an RTT probe; call ~1x/sec from the render thread. */
    public void sendPing() {
        if (!running) return;
        PingPacket p = new PingPacket();
        p.timestamp = System.nanoTime();
        send(p);
    }

    /** Samples transfer rates; call ~4x/sec from the render thread (DebugInfo provider). */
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

    /** Registers the F3 network section. Call once after a successful connect.
     *  Unregistered in disconnect() so rejoins don't stack stale sections. */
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
            out.add(String.format("  pending world edits: %d", pendingWorldEdits.size()));
        };
        DebugInfo.register(debugProvider);
    }

    private static String humanBytes(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format("%.1f KB", b / 1024f);
        return String.format("%.2f MB", b / 1048576f);
    }
}
