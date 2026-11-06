package net.openvoxel.client.net;

import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.client.ClientMain;
import net.openvoxel.client.ServerUiScreen;
import net.openvoxel.client.SessionInfo;
import net.openvoxel.client.UiTextures;

import java.io.ByteArrayInputStream;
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
import net.openvoxel.engine.net.StackIO;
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

            Protocol.writeFrame(out, new Protocol.PayloadWriter().id(Protocol.HELLO)
                    .utf(net.openvoxel.engine.EngineVersion.get())
                    .utf(session.username != null ? session.username : "Player")
                    .utf(session.uuid != null ? session.uuid : "")
                    .utf(session.token != null ? session.token : "")
                    .utf(serverId)
                    .toArray());

            byte[] resp = Protocol.readFrame(in);
            if (resp == null) throw new IOException("server closed during handshake");
            int id = resp[0] & 0xff;
            if (id == Protocol.KICK) {
                String reason = new Protocol.PayloadReader(resp, 1).utf();
                throw new IOException("kicked: " + reason);
            }
            if (id != Protocol.HELLO_ACK) throw new IOException("unexpected handshake response " + id);

            Protocol.PayloadReader r = new Protocol.PayloadReader(resp, 1);
            int ok = r.u8(); r.utf();
            double sx = r.f64(), sy = r.f64(), sz = r.f64();
            if (ok != 1) throw new IOException("login rejected");
            // Seed was appended to HELLO_ACK after spawnZ; older servers don't
            // send it. EOF on readLong is not fatal — seed just stays 0.
            try { world.setServerSeed(r.i64()); }
            catch (java.io.EOFException ignored) { }
            // Health was appended after the seed (entity persistence); older
            // servers don't send it — default full.
            float health = 20f;
            try { health = r.f32(); }
            catch (java.io.EOFException ignored) { }
            // Server view-distance cap (appended after health; EOF-tolerant).
            // The client's render-distance setting is clamped to this.
            try {
                net.openvoxel.engine.VoxelEngine.getEngine()
                        .setServerViewDistanceCap(r.u8());
            } catch (java.io.EOFException ignored) { }

            // v15 login state machine, step 3: pre-login ENDS here. The
            // confirm is written raw (send() still refuses frames), then
            // loggedIn flips — from this point (and only this point) the
            // client may transmit. The server mirrors the state: it sends
            // nothing but HELLO_ACK until it sees this confirm.
            Protocol.writeFrame(out, new Protocol.PayloadWriter()
                    .id(Protocol.HELLO_CONFIRM).toArray());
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
                Protocol.PayloadReader r = new Protocol.PayloadReader(frame, 1);
                if (PACKET_DEBUG) {
                    System.out.println("[pkt] id=0x" + Integer.toHexString(frame[0] & 0xff)
                            + " len=" + frame.length);
                }
                switch (frame[0] & 0xff) {
                    case Protocol.CHUNK: {
                        int cx = r.i32(), cz = r.i32();
                        int rawLen = (int) r.u32(), compLen = (int) r.u32();
                        byte[] comp = new byte[compLen];
                        r.bytes(comp);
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
                        long[] states = inflateStates(comp, rawLen);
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
                        int x = r.i32(), y = r.i32(), z = r.i32(); long state = r.i64();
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
                        String reason = r.utf();
                        running = false;
                        listener.onKicked(reason);
                        return;
                    }
                    case Protocol.PONG: {
                        // In-game RTT probe reply: server echoes our timestamp.
                        long ts = r.i64();
                        pingMs = (System.nanoTime() - ts) / 1_000_000f;
                        break;
                    }
                    case Protocol.GAME_MODE: {
                        // Authoritative per-player game mode. The client
                        // only reads it (E palette gate); the server enforces
                        // the real rule on CREATIVE_SET_HELD.
                        net.openvoxel.engine.entity.PlayerEntity lp =
                                net.openvoxel.engine.VoxelEngine.getEngine().getLocalPlayer();
                        if (lp != null) lp.gameMode = r.u8();
                        break;
                    }
                    case Protocol.WEATHER: {
                        // Authoritative weather for this player (the server
                        // picks the form from the local biome). Rendering is
                        // a local particle column — no per-particle traffic.
                        net.openvoxel.engine.particles.Weather.set(r.u8());
                        break;
                    }
                    case Protocol.TIME: {
                        // Authoritative world clock (20 tps, 24000/day). The
                        // client advances locally between pushes so sun/moon
                        // phase is smooth and identical for every player.
                        net.openvoxel.engine.rendering.SkyState.sync(r.u32());
                        break;
                    }
                    case Protocol.CLOUDS: {
                        // Sky cloud cover 0..255 — drives the cloud layer
                        // and overcast sky dimming. Eased client-side.
                        net.openvoxel.engine.rendering.SkyState.setClouds(r.u8());
                        break;
                    }
                    case Protocol.PLAYER_JOIN: {
                        String uuid = r.utf(), username = r.utf();
                        RemotePlayers.Player p = remotePlayers.add(uuid, username);
                        // Servers that broadcast ENTITY_HANDS append the
                        // server-side entity id here; older servers don't —
                        // EOF is fine (hands just never resolve).
                        try { remotePlayers.bindEntityId(uuid, r.i32()); }
                        catch (IOException e) { /* older server: no entity id */ }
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
                        String uuid = r.utf();
                        remotePlayers.remove(uuid);
                        System.out.println("[net] player left: " + uuid);
                        break;
                    }
                    case Protocol.PLAYER_STATE: {
                        int entityId = r.i32();
                        double x = r.f32(), y = r.f32(), z = r.f32();
                        float yaw = (float) Protocol.yawFromWire(r.u16());
                        float pitch = (float) Protocol.pitchFromWire(r.i16());
                        int flags = r.u8();
                        remotePlayers.updateStateById(entityId, x, y, z, yaw, pitch, flags);
                        break;
                    }
                    case Protocol.PLAYER_SWING: {
                        remotePlayers.startSwingById(r.i32());
                        break;
                    }
                    case Protocol.CHAT: {
                        String sender = r.utf(), message = r.utf();
                        // Net-reader thread -> ChatHud.addLine is thread-safe;
                        // render picks the line up next frame.
                        ChatHud.addLine(
                                sender.isEmpty() ? message : "<" + sender + "> " + message);
                        break;
                    }
                    case Protocol.ENTITY_SPAWN: {
                        // Parsed through frameData (DataInput) — the type-2
                        // payload tail is a StackIO stack, which PayloadReader
                        // can't read.
                        DataInputStream data = frameData(frame);
                        int entityId = data.readInt();
                        int entityType = data.readUnsignedByte();
                        double ex = data.readDouble(), ey = data.readDouble(), ez = data.readDouble();
                        double evx = data.readDouble(), evy = data.readDouble(), evz = data.readDouble();
                        if (entityType == 1) { // FALLING_BLOCK
                            long blockState = data.readLong();
                            fallingBlocks.onSpawn(entityId, ex, ey, ez, evx, evy, evz, blockState);
                        } else if (entityType == 2) { // ITEM (ground drop): trailing stack
                            itemDrops.onSpawn(entityId, ex, ey, ez, evx, evy, evz,
                                    StackIO.read(data));
                        }
                        break;
                    }
                    case Protocol.ENTITY_VELOCITY: {
                        int entityId = r.i32();
                        double vx = r.f64(), vy = r.f64(), vz = r.f64();
                        fallingBlocks.onVelocity(entityId, vx, vy, vz);
                        itemDrops.onVelocity(entityId, vx, vy, vz); // no-op unless tracked
                        break;
                    }
                    case Protocol.ENTITY_RIDE: {
                        listener.onRide(r.i32());
                        break;
                    }
                    case Protocol.ENTITY_REMOVE: {
                        int entityId = r.i32();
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
                        DataInputStream data = frameData(frame);
                        int entityId = data.readInt();
                        ItemStack mainHand = StackIO.read(data);
                        ItemStack offHand = StackIO.read(data);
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
                        float health = r.f32();
                        boolean dead = r.u8() != 0;
                        listener.onHealth(health, dead);
                        break;
                    }
                    case Protocol.SPAWN: {
                        // Server force-positioned us (respawn).
                        listener.onServerSpawn(r.f64(), r.f64(), r.f64(), (r.u8() & 1) != 0);
                        break;
                    }
                    case Protocol.UI_OPEN: {
                        // Server-driven declarative UI (v9). Everything is
                        // capped and unknown types dropped -- the server
                        // sends data, never layout logic.
                        int uiId = r.i32();
                        String title = cap(r.utf(), Protocol.UI_MAX_TITLE);
                        int wPct = r.u8(), hPct = r.u8();
                        int count = Math.min(r.u8(), Protocol.UI_MAX_ELEMENTS);
                        List<ServerUiScreen.Element> els = new ArrayList<>();
                        for (int i = 0; i < count; i++) {
                            int type = r.u8();
                            String id = cap(r.utf(), Protocol.UI_MAX_ID);
                            String text = cap(r.utf(), Protocol.UI_MAX_TEXT);
                            String value = cap(r.utf(), Protocol.UI_MAX_TEXT);
                            String extra = cap(r.utf(), Protocol.UI_MAX_TEXT);
                            int ex = r.u8(), ey = r.u8(), ew = r.u8(), eh = r.u8();
                            String windowId = cap(r.utf(), Protocol.UI_MAX_ID);
                            int color = r.i32(); // text color 0xRRGGBB, -1 = theme (v15)
                            if (type >= ServerUiScreen.TYPE_LABEL
                                    && type <= ServerUiScreen.TYPE_WINDOW) {
                                els.add(new ServerUiScreen.Element(
                                        type, id, text, value, extra, ex, ey, ew, eh, windowId, color));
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
                        String assetId = cap(r.utf(), Protocol.UI_MAX_ID);
                        long len = r.u32();
                        if (len > 0 && len <= Protocol.UI_MAX_ASSET_BYTES) {
                            byte[] png = new byte[(int) len];
                            r.bytes(png);
                            UiTextures.put(assetId, png);
                        }
                        break;
                    }
                    case Protocol.UI_CLOSE: {
                        int uiId = r.i32();
                        ClientMain.runOnMainThread(() ->
                                ServerUiScreen.closeFromServer(uiId));
                        break;
                    }
                    case Protocol.UI_UPDATE: {
                        int uiId = r.i32();
                        String elementId = cap(r.utf(), Protocol.UI_MAX_ID);
                        int flags = r.u8();
                        String text = (flags & 1) != 0 ? cap(r.utf(), Protocol.UI_MAX_TEXT) : null;
                        String value = (flags & 2) != 0 ? cap(r.utf(), Protocol.UI_MAX_TEXT) : null;
                        ClientMain.runOnMainThread(() ->
                                ServerUiScreen.updateFromServer(
                                        uiId, elementId, text, value));
                        break;
                    }
                    case Protocol.ASSET: {
                        // Server-pushed plugin asset (v14): write to the
                        // disk cache; Texture resolves cache-first, so the
                        // file must simply exist before first render.
                        DataInputStream data = frameData(frame);
                        String path = data.readUTF();
                        int len = data.readInt();
                        byte[] bytes = new byte[len];
                        data.readFully(bytes);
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
                        Protocol.PayloadReader pr = new Protocol.PayloadReader(frame, 1);
                        int count = pr.u8();
                        java.util.List<Material.SyncedDef> defs = new java.util.ArrayList<>(count);
                        for (int i = 0; i < count; i++) {
                            int id = pr.i32();
                            String name = pr.utf();
                            String model = pr.utf();
                            String texture = pr.utf();
                            int maxStack = pr.i32();
                            Material.Behavior behavior = Material.Behavior.values()[pr.u8()];
                            String target = pr.utf();
                            boolean animated = pr.u8() != 0;
                            int tagCount = pr.u8();
                            java.util.Set<String> tags = new java.util.LinkedHashSet<>();
                            for (int t = 0; t < tagCount; t++) tags.add(pr.utf());
                            defs.add(new Material.SyncedDef(name, id,
                                    model.isEmpty() ? null : model,
                                    texture.isEmpty() ? null : texture,
                                    maxStack, tags, behavior,
                                    target.isEmpty() ? null : target, animated));
                        }
                        Material.applySyncedRegistry(defs);
                        System.out.println("[items] server registry applied: " + count + " custom materials");
                        break;
                    }
                    case Protocol.INVENTORY_SYNC: {
                        // Server-authoritative inventory push (v10). Parsed on
                        // the reader, applied on the render thread — the local
                        // PlayerEntity and the container mirror are game state
                        // and may only be touched where the UI reads them.
                        DataInputStream data = frameData(frame);
                        int windowId = data.readUnsignedShort();
                        boolean full = data.readUnsignedByte() != 0;
                        // Over-cap counts are truncated, never trusted.
                        int entryCount = Math.min(data.readUnsignedShort(),
                                Protocol.MAX_INVENTORY_SLOTS + 8);
                        int[] slots = new int[entryCount];
                        ItemStack[] stacks = new ItemStack[entryCount];
                        for (int i = 0; i < entryCount; i++) {
                            slots[i] = data.readUnsignedShort();
                            stacks[i] = StackIO.read(data); // null = empty slot
                        }
                        int hotbarSelection = data.readUnsignedByte();
                        ClientMain.runOnMainThread(() ->
                                clientInventory.applySync(windowId, full, slots, stacks,
                                        hotbarSelection));
                        break;
                    }
                    case Protocol.CONTAINER_OPEN: {
                        // Server opened a container window (v10). Phase 6
                        // builds the UI from the listener hook; for now the
                        // slot mirror is all that consumes this.
                        DataInputStream data = frameData(frame);
                        int windowId = data.readUnsignedShort();
                        String title = cap(data.readUTF(), Protocol.UI_MAX_TITLE);
                        int size = Math.min(data.readUnsignedShort(),
                                Protocol.MAX_INVENTORY_SLOTS);
                        System.out.println("[net] container opened: \"" + title
                                + "\" (window " + windowId + ", " + size + " slots)");
                        ClientMain.runOnMainThread(() ->
                                clientInventory.openContainer(windowId, title, size));
                        break;
                    }
                    case Protocol.CONTAINER_CLOSE: {
                        int windowId = frameData(frame).readUnsignedShort();
                        ClientMain.runOnMainThread(() ->
                                clientInventory.closeContainer(windowId));
                        break;
                    }
                    case Protocol.PARTICLE: {
                        // Plugin-driven effect: exact spawn, rendered by the
                        // particle engine on the render thread (thread-safe
                        // queue — we're on the net thread here).
                        String style = r.utf();
                        double x = r.f64(), y = r.f64(), z = r.f64();
                        int count = r.u16();
                        int color = r.i32();
                        float vx = r.f32(), vy = r.f32(), vz = r.f32();
                        float sizeScale = r.f32();
                        net.openvoxel.engine.particles.ParticleEngine.spawnDirect(
                                style, x, y, z, count, color, vx, vy, vz, sizeScale);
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
        send(new Protocol.PayloadWriter().id(Protocol.SET_BLOCK)
                .i32(x).i32(y).i32(z).i64(state).toArray());
    }

    public void sendChat(String message) {
        send(new Protocol.PayloadWriter().id(Protocol.CHAT)
                .utf(message).toArray());
    }

    /** Client's effective render distance — the server streams and prunes
     *  chunks by this so its sentChunks set stays in lockstep with what
     *  this client actually holds. Sent on join and on every live change. */
    public void sendRenderDistance(int distance) {
        send(new Protocol.PayloadWriter().id(Protocol.SET_RENDER_DISTANCE)
                .u8(distance).toArray());
    }

    /** Death-screen respawn request (v6): server answers with SPAWN + HEALTH. */
    public void sendRespawn() {
        send(new Protocol.PayloadWriter().id(Protocol.RESPAWN).toArray());
    }

    public void sendPlayerPos(double x, double y, double z, float yawDeg, float pitchDeg,
                              int poseFlags) {
        send(new Protocol.PayloadWriter().id(Protocol.PLAYER_POS)
                .f32((float) x).f32((float) y).f32((float) z)
                .u16(Protocol.yawToWire(yawDeg)).i16(Protocol.pitchToWire(pitchDeg))
                .u8(poseFlags).toArray());
    }

    /** Interact (attack/use) arm swing — relayed to other players. */
    public void sendSwing() {
        send(new Protocol.PayloadWriter().id(Protocol.PLAYER_SWING).toArray());
    }

    /** Creative palette pick: ask the server to put this block in the main
     *  hand (v11). The INV sync applies it; nothing is granted locally. */
    public void sendCreativeSetHeld(int blockTypeId) {
        send(new Protocol.PayloadWriter().id(Protocol.CREATIVE_SET_HELD)
                .i32(blockTypeId).toArray());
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
        send(new Protocol.PayloadWriter().id(Protocol.ENTITY_RIDE).toArray());
    }

    /** Inventory click (v10): window 0 = player inventory, &gt;0 = the open
     *  container. action is a Protocol.CLICK_* constant; the server answers
     *  with INVENTORY_SYNC. */
    public void sendSlotClick(int windowId, int slotId, int action) {
        send(u16(u16(new Protocol.PayloadWriter().id(Protocol.SLOT_CLICK), windowId), slotId)
                .u8(action).toArray());
    }

    /** Ask the server to open the container block at (x, y, z) (v10). The
     *  server answers with CONTAINER_OPEN + INVENTORY_SYNC, or nothing. */
    public void sendOpenContainer(int x, int y, int z) {
        send(new Protocol.PayloadWriter().id(Protocol.OPEN_CONTAINER)
                .i32(x).i32(y).i32(z).toArray());
    }

    /** Close the open container window (v10); the server echoes CONTAINER_CLOSE. */
    public void sendContainerClose(int windowId) {
        send(u16(new Protocol.PayloadWriter().id(Protocol.CONTAINER_CLOSE), windowId).toArray());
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

    /** java.io.DataInput view of a frame payload (past the id byte): u16,
     *  readUTF and StackIO all need DataInput, which PayloadReader isn't. */
    private static DataInputStream frameData(byte[] frame) {
        return new DataInputStream(new ByteArrayInputStream(frame, 1, frame.length - 1));
    }

    /** PayloadWriter has no u16 — write it as two big-endian bytes (the same
     *  order DataOutputStream.writeShort uses). */
    private static Protocol.PayloadWriter u16(Protocol.PayloadWriter w, int v) {
        return w.u8((v >>> 8) & 0xff).u8(v & 0xff);
    }

    /** Server-UI interaction report (v9): click / input / close. */
    public void sendUiEvent(int uiId, String elementId, String action, String value) {
        send(new Protocol.PayloadWriter().id(Protocol.UI_EVENT)
                .i32(uiId).utf(cap(elementId, Protocol.UI_MAX_ID))
                .utf(cap(action, 16)).utf(cap(value, Protocol.UI_MAX_TEXT)).toArray());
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
        send(new Protocol.PayloadWriter().id(Protocol.PING)
                .i64(System.nanoTime()).toArray());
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
