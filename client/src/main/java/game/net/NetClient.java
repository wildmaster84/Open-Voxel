package game.net;

import engine.net.Protocol;
import game.ClientMain;
import game.SessionInfo;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.zip.Inflater;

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
    public interface Listener {
        /** health: the player's saved health (server entity store); 20 for
         *  old servers and fresh spawns. */
        void onWelcome(float spawnX, float spawnY, float spawnZ, float health);
        void onKicked(String reason);
        void onDisconnected();
    }

    private final RemoteWorld world;
    private final Listener listener;
    private final RemotePlayers remotePlayers = new RemotePlayers();
    private final FallingBlocks fallingBlocks = new FallingBlocks();
    private Socket socket;
    private DataOutputStream out;
    private volatile boolean running = false;
    /** Net -> render thread handoff: applied once per game tick, so the
     *  mesher never sees a chunk mid-mutation. */
    private final Queue<Runnable> pendingWorldEdits = new ConcurrentLinkedQueue<>();
    // ---- stats (F3 overlay) ----
    private final java.util.concurrent.atomic.AtomicLong bytesIn = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong bytesOut = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong framesIn = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong framesOut = new java.util.concurrent.atomic.AtomicLong();
    private volatile long lastBytesIn, lastBytesOut;
    private volatile float downKbPerSec, upKbPerSec;
    private volatile long lastRateSample;
    /** Round-trip of the last PING->PONG, ms (-1 = none yet). */
    private volatile float pingMs = -1f;

    public NetClient(RemoteWorld world, Listener listener) {
        this.world = world;
        this.listener = listener;
    }

    /** Remote player tracking/rendering (join/leave/state packets). */
    public RemotePlayers getRemotePlayers() { return remotePlayers; }
    public FallingBlocks getFallingBlocks() { return fallingBlocks; }

    /** Connects and performs the HELLO handshake. Blocks until HELLO_ACK or failure. */
    public void connect(String host, int port, SessionInfo session, String serverId) throws IOException {
        try {
            socket = new Socket(host, port);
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
            float sx = r.f32(), sy = r.f32(), sz = r.f32();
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
                            engine.VoxelEngine eng = engine.VoxelEngine.getEngine();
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
                                engine.VoxelEngine eng = engine.VoxelEngine.getEngine();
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
                        float x = r.f32(), y = r.f32(), z = r.f32();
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
                        engine.ui.ChatHud.addLine(
                                sender.isEmpty() ? message : "<" + sender + "> " + message);
                        break;
                    }
                    case Protocol.ENTITY_SPAWN: {
                        int entityId = r.i32();
                        int entityType = r.u8();
                        float ex = r.f32(), ey = r.f32(), ez = r.f32();
                        if (entityType == 1) { // FALLING_BLOCK
                            long blockState = r.i64();
                            fallingBlocks.onSpawn(entityId, ex, ey, ez, blockState);
                        }
                        break;
                    }
                    case Protocol.ENTITY_REMOVE: {
                        int entityId = r.i32();
                        fallingBlocks.onRemove(entityId);
                        break;
                    }
                    default: break;
                }
            }
        } catch (IOException e) {
            System.out.println("[net] connection lost: " + e.getMessage());
        } finally {
            running = false;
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
            return engine.net.ChunkCodec.decode(raw);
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

    public void sendPlayerPos(float x, float y, float z, float yawDeg, float pitchDeg, float health,
                              int poseFlags) {
        send(new Protocol.PayloadWriter().id(Protocol.PLAYER_POS)
                .f32(x).f32(y).f32(z).f32(yawDeg).f32(pitchDeg).f32(health)
                .u8(poseFlags).toArray());
    }

    /** Interact (attack/use) arm swing — relayed to other players. */
    public void sendSwing() {
        send(new Protocol.PayloadWriter().id(Protocol.PLAYER_SWING).toArray());
    }

    private void send(byte[] frame) {
        if (!running) return;
        bytesOut.addAndGet(frame.length + 4);
        framesOut.incrementAndGet();
        try { Protocol.writeFrame(out, frame); } catch (IOException e) {
            System.out.println("[net] send failed (dropping edit): " + e.getMessage());
        }
    }

    public void disconnect() {
        running = false;
        remotePlayers.detachWorld();
        if (debugProvider != null) {
            engine.ui.DebugInfo.unregister(debugProvider);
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

    private engine.ui.DebugInfo.Provider debugProvider;

    /** Registers the F3 network section. Call once after a successful connect.
     *  Unregistered in disconnect() so rejoins don't stack stale sections. */
    public void registerDebugInfo() {
        if (debugProvider != null) engine.ui.DebugInfo.unregister(debugProvider);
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
        engine.ui.DebugInfo.register(debugProvider);
    }

    private static String humanBytes(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format("%.1f KB", b / 1024f);
        return String.format("%.2f MB", b / 1048576f);
    }
}
