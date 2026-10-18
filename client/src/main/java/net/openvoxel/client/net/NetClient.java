package net.openvoxel.client.net;

import net.openvoxel.engine.net.Protocol;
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
import net.openvoxel.engine.net.ChunkCodec;
import net.openvoxel.engine.net.StackIO;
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
            DataInputStream in = new DataInputStream(socket.getInputStream());
            out = new DataOutputStream(socket.getOutputStream());

            Protocol.writeFrame(out, new Protocol.PayloadWriter().id(Protocol.HELLO)
                    .i32(Protocol.VERSION)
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

            running = true;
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
                        String uuid = r.utf();
                        double x = r.f64(), y = r.f64(), z = r.f64();
                        float yaw = r.f32(), pitch = r.f32();
                        int flags = 0;
                        try { flags = r.u8(); }
                        catch (IOException e) { /* older server: no pose flags */ }
                        remotePlayers.updateState(uuid, x, y, z, yaw, pitch, flags);
                        break;
                    }
                    case Protocol.PLAYER_SWING: {
                        remotePlayers.startSwing(r.utf());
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
                            if (type >= ServerUiScreen.TYPE_LABEL
                                    && type <= ServerUiScreen.TYPE_WINDOW) {
                                els.add(new ServerUiScreen.Element(
                                        type, id, text, value, extra, ex, ey, ew, eh, windowId));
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
                        ClientMain.runOnMainThread(() ->
                                clientInventory.applySync(windowId, full, slots, stacks));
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

    private static long[] inflateStates(byte[] comp, int rawLen) throws IOException {
        byte[] raw = new byte[rawLen];
        // NOTE: no try-with-resources — Inflater.close() only exists on JDK
        // 12+; the launcher ships jre-11 and TW-R would compile (against a
        // newer javac API) then NoSuchMethodError at runtime.
        Inflater inf = new Inflater();
        try {
            inf.setInput(comp);
            int got = inf.inflate(raw);
            if (got != rawLen) throw new IOException("short chunk inflate: " + got + "/" + rawLen);
        } catch (java.util.zip.DataFormatException e) {
            throw new IOException("bad chunk data: " + e.getMessage());
        } finally {
            inf.end();
        }
        try {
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

    /** Death-screen respawn request (v6): server answers with SPAWN + HEALTH. */
    public void sendRespawn() {
        send(new Protocol.PayloadWriter().id(Protocol.RESPAWN).toArray());
    }

    public void sendPlayerPos(double x, double y, double z, float yawDeg, float pitchDeg, float health,
                              int poseFlags) {
        send(new Protocol.PayloadWriter().id(Protocol.PLAYER_POS)
                .f64(x).f64(y).f64(z).f32(yawDeg).f32(pitchDeg).f32(health)
                .u8(poseFlags).toArray());
    }

    /** Interact (attack/use) arm swing — relayed to other players. */
    public void sendSwing() {
        send(new Protocol.PayloadWriter().id(Protocol.PLAYER_SWING).toArray());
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
        if (!running) return;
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
