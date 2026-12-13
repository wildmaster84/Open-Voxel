package net.openvoxel.client.net;

import net.openvoxel.engine.character.ModelData;
import net.openvoxel.engine.character.PlayerRenderer;
import net.openvoxel.engine.character.PlayerModel;
import net.openvoxel.engine.entity.PlayerEntity;
import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.rendering.WorldQuads;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;

import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.light.LightEngine;
import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.world.World;

/**
 * Remote player tracking + rendering. The net reader thread updates
 * targets; the render thread lerps current positions toward them and draws
 * each player through their own PlayerRenderer (own VBO + skin/model).
 * Appearance (skin + optional custom model) is fetched per uuid from the
 * auth server by AppearanceLoader on first sight.
 */
public final class RemotePlayers {
    /** Scratch transform for held items (render thread only). */
    private static final Matrix4f HELD_MAT = new Matrix4f();

    /** Standing body-vs-head catch-up margin, in degrees. Must match
     *  Renderer.HEAD_YAW_MARGIN so a remote body splits from its head by the
     *  same amount a local one does. */
    private static final float HEAD_YAW_MARGIN = 55f;

    public static final class Player {
        public final String uuid;
        public final String username;
        /** Entity view of this remote player â€” position/rotation state in the
         *  World's entity list (server-assigned id once the server sends one). */
        public final PlayerEntity entity = new PlayerEntity();
        final PlayerRenderer renderer = new PlayerRenderer();
        // Targets written by the net thread; current lerped on render thread.
        // Positions are f64 (world coordinates; f32 quantizes far out).
        volatile double tx, ty, tz;
        volatile float tyaw, tpitch;
        double x, y, z;
        float yaw, pitch;
        /** Body/head split. The wire carries the LOOK yaw, so the body has to
         *  be derived here (see the render loop) or the whole body turns with
         *  the head. */
        float bodyYaw, headYaw;
        boolean bodyYawInit;
        float walkPhase, walkAmount;
        volatile int poseFlags;
        boolean appearanceLoaded;
        /** Hand attach points for held items, feet-relative block units.
         *  Defaults match PlayerModel's arm pivots minus arm length; a
         *  custom model refines them via noteModel(). */
        volatile float handRx = -0.375f, handRy = 0.75f, handRz = 0f;
        volatile float handLx =  0.375f, handLy = 0.75f, handLz = 0f;

        Player(String uuid, String username) {
            this.uuid = uuid;
            this.username = username;
            entity.uuid = uuid;
            entity.username = username;
        }

        /** Records the arm hand points of the model about to be rendered so
         *  held items ride custom arms. Hand = the arm part's lowest vertex
         *  (the wrist), at the part pivot's x/z. Called from
         *  AppearanceLoader right after setModel(). */
        void noteModel(ModelData data) {
            if (data == null) return;
            for (ModelData.Part part : data.parts) {
                boolean right = part.name.equals("arm_r");
                if (!right && !part.name.equals("arm_l")) continue;
                float minY = Float.MAX_VALUE;
                for (int i = 0; i < part.vertexCount; i++) {
                    float vy = data.vertices[(part.startVertex + i) * ModelData.STRIDE + 1];
                    if (vy < minY) minY = vy;
                }
                if (minY == Float.MAX_VALUE) continue; // empty part â€” keep default
                if (right) { handRx = part.px; handRy = minY; handRz = part.pz; }
                else       { handLx = part.px; handLy = minY; handLz = part.pz; }
            }
        }
    }

    private final Map<String, Player> players = new ConcurrentHashMap<>();
    /** Server-side entity id -> player, for resolving ENTITY_HANDS (the id
     *  arrives appended to PLAYER_JOIN; older servers don't send it, in
     *  which case hands simply never resolve and nothing renders). */
    private final Map<Integer, Player> byEntityId = new ConcurrentHashMap<>();
    // Renderers awaiting GL disposal. PlayerRenderer.dispose() runs GL calls
    // (glDeleteBuffers/VAOs/shader/textures), so it must execute on the
    // render thread where a context is current -- remove() runs on the net
    // thread and was crashing the JVM (nglDeleteBuffers).
    private final Queue<PlayerRenderer> disposeQueue = new ConcurrentLinkedQueue<>();
    private World world; // set on world join; entity registry

    /** Called by NetClient when the client enters a remote world. */
    public void attachWorld(World w) { this.world = w; }

    public void detachWorld() {
        if (world != null) for (Player p : players.values()) world.removeEntity(p.entity.entityId);
        this.world = null;
    }

    public Player add(String uuid, String username) {
        // Idempotent: a duplicate JOIN (shouldn't happen post-lock, but
        // forward-compat) keeps the existing entry.
        Player existing = players.get(uuid);
        if (existing != null) return existing;
        Player p = new Player(uuid, username);
        players.putIfAbsent(uuid, p);
        Player added = players.get(uuid);
        if (world != null) {
            added.entity.position.set(p.tx, p.ty, p.tz); // start at net target
            world.addEntity(added.entity);
        }
        return added;
    }

    public Player get(String uuid) { return players.get(uuid); }

    /** Binds a server-side entity id (appended to PLAYER_JOIN) so
     *  ENTITY_HANDS frames can find the player they belong to. */
    public void bindEntityId(String uuid, int entityId) {
        if (entityId == 0) return;
        Player p = players.get(uuid);
        if (p != null) byEntityId.put(entityId, p);
    }

    /** Remote player by server entity id; null when unknown. */
    public Player getByEntityId(int entityId) { return byEntityId.get(entityId); }

    public void remove(String uuid) {
        Player p = players.remove(uuid);
        if (p != null) {
            byEntityId.values().removeIf(other -> other == p);
            if (world != null) world.removeEntity(p.entity.entityId);
            disposeQueue.add(p.renderer); // GL dispose happens on render thread
        }
    }
    public void clear() {
        // Only called from ClientMain.disconnect() â€” always the render
        // thread with a live GL context (UI callbacks, world tick,
        // exit-to-menu, and the engine shutdown hook, which fires while
        // the context is still current). Dispose inline: after a world
        // leave, render() never runs again, so renderers merely enqueued
        // here would leak their VBO/VAO/shader/textures. remove() keeps
        // the queue path â€” PLAYER_LEAVE lands mid-session on the net thread.
        for (Player p : players.values()) p.renderer.dispose();
        players.clear();
        byEntityId.clear();
    }
    /** Net-thread: position + view update for one player. */
    public void updateState(String uuid, double x, double y, double z, float yaw, float pitch) {
        updateState(uuid, x, y, z, yaw, pitch, 0);
    }

    public void updateState(String uuid, double x, double y, double z, float yaw, float pitch, int flags) {
        Player p = players.get(uuid);
        if (p == null) return;
        applyState(p, x, y, z, yaw, pitch, flags);
    }

    /** Net-thread: position + view update by server entity id (the
     *  PLAYER_STATE wire format since v15 — ids beat uuid strings). */
    public void updateStateById(int entityId, double x, double y, double z,
                                float yaw, float pitch, int flags) {
        Player p = byEntityId.get(entityId);
        if (p == null) return;
        applyState(p, x, y, z, yaw, pitch, flags);
    }

    private void applyState(Player p, double x, double y, double z,
                            float yaw, float pitch, int flags) {
        p.tx = x; p.ty = y; p.tz = z; p.tyaw = yaw; p.tpitch = pitch;
        p.poseFlags = flags;
        p.entity.position.set(x, y, z); // entity state = server-authoritative target
        p.entity.yaw = yaw; p.entity.pitch = pitch;
        // Teleport-scale jump: snap the render position instead of sliding
        // across the map (lerp is for walking, not /tp).
        double dx = p.tx - p.x, dy = p.ty - p.y, dz = p.tz - p.z;
        if (dx * dx + dy * dy + dz * dz > 100.0) { // > 10 blocks
            p.x = p.tx; p.y = p.ty; p.z = p.tz;
            p.yaw = p.tyaw; p.pitch = p.tpitch;
            p.bodyYaw = p.yaw; p.bodyYawInit = true; // no body swing across a /tp
        }
    }

    /** Net-thread: play the interact arm swing on one player. */
    public void startSwing(String uuid) {
        Player p = players.get(uuid);
        if (p != null) p.renderer.triggerSwing();
    }

    /** Net-thread: arm swing by server entity id (PLAYER_SWING since v15). */
    public void startSwingById(int entityId) {
        Player p = byEntityId.get(entityId);
        if (p != null) p.renderer.triggerSwing();
    }

    /** Render-thread: interpolate + draw everyone. Call once per frame. */
    public void render(float dt, Matrix4f projection, Matrix4f view) {
        // Drain pending disposals first: a GL context is current HERE.
        for (PlayerRenderer r; (r = disposeQueue.poll()) != null;) r.dispose();

        float lerp = Math.min(1f, dt * 12f); // ~80ms catch-up
        // Camera-relative: the view matrix carries no translation (f64 world).
        Vector3d cam = VoxelEngine.getEngine().getCamera().getPosition();
        double camX = cam.x, camY = cam.y + Camera.EYE_OFFSET, camZ = cam.z;
        // Held-item batch state, set up lazily on the first visible hand
        //  (PlayerRenderer's shader path runs between our quads, so the
        //  WorldQuads flush re-establishes program/texture per draw).
        boolean handsReady = false;
        World handWorld = null;
        LightEngine handLight = null;
        float handDay = 1f;
        for (Player p : players.values()) {
            // Walk animation: distance moved since last frame drives the swing.
            double dx = p.tx - p.x, dy = p.ty - p.y, dz = p.tz - p.z;
            float dist = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            p.x += dx * lerp;
            p.y += dy * lerp;
            p.z += dz * lerp;
            float dyaw = wrapDeg(p.tyaw - p.yaw);
            p.yaw += dyaw * lerp;
            p.pitch += (p.tpitch - p.pitch) * lerp;

            // Walk cycle from the distance ACTUALLY moved this frame â€” using
            // the remaining gap (dist) over-advances the phase during lerp
            // catch-up, which made remote walking look comically fast.
            float moved = dist * lerp;
            float speed = moved / Math.max(dt, 1e-4f);
            float target = Math.min(1f, speed / 4.3f);
            p.walkAmount += (target - p.walkAmount) * Math.min(1f, dt * 8f);
            p.walkPhase += moved * 2.2f; // stride length in radians per block

            // Body/head yaw split, same rule the local player uses (Renderer):
            // the wire only carries the look yaw, so the body is derived here.
            // Walking, the body turns to face where it is going; standing, it
            // only catches up once the head passes the margin. Feeding the look
            // yaw straight in as the body yaw (what this used to do) turned the
            // whole body every time a remote player moved their head.
            if (!p.bodyYawInit) { p.bodyYaw = p.yaw; p.bodyYawInit = true; }
            float yawDiff = wrapDeg(p.yaw - p.bodyYaw);
            float yawFollow = Math.min(1f, dt * 8f);
            if (p.walkAmount > 0.3f) {
                p.bodyYaw += yawDiff * yawFollow;
            } else if (Math.abs(yawDiff) > HEAD_YAW_MARGIN) {
                float targetYaw = p.yaw - HEAD_YAW_MARGIN * Math.signum(yawDiff);
                p.bodyYaw += wrapDeg(targetYaw - p.bodyYaw) * yawFollow;
            }
            p.headYaw = wrapDeg(p.yaw - p.bodyYaw);

            // Pose from the networked flags: crouch wins, then airborne,
            // then sprint; plain movement is the walk cycle.
            int f = p.poseFlags;
            int pose = (f & Protocol.POSE_RIDING) != 0 ? PlayerRenderer.POSE_RIDE
                    : (f & Protocol.POSE_SITTING) != 0 ? PlayerRenderer.POSE_SIT
                    : (f & Protocol.POSE_CROUCH) != 0 ? PlayerRenderer.POSE_CROUCH
                        : (f & Protocol.POSE_AIRBORNE) != 0 ? PlayerRenderer.POSE_AIRBORNE
                        : (f & Protocol.POSE_SPRINT) != 0 ? PlayerRenderer.POSE_RUN
                        : PlayerRenderer.POSE_NORMAL;

            p.renderer.render(new Vector3f((float) (p.x - camX), (float) (p.y - camY), (float) (p.z - camZ)),
                    p.x, p.y, p.z,
                    p.bodyYaw, p.headYaw, p.pitch,
                    p.walkPhase, p.walkAmount, pose, projection, view);

            // Held items (ENTITY_HANDS-mirrored stacks). Static grip pose â€”
            // arm-swing replication would need the renderer's private
            // swing state, which the engine doesn't expose.
            ItemStack mainHand = p.entity.mainHand();
            ItemStack offHand = p.entity.offHand();
            if (mainHand == null && offHand == null) continue;
            if (!handsReady) {
                handsReady = true;
                WorldQuads.begin(projection, view);
                handWorld = VoxelEngine.getEngine().getWorld();
                handLight = VoxelEngine.getLightEngine();
                handDay = VoxelEngine.getEngine().getRenderer() != null
                        ? VoxelEngine.getEngine().getRenderer().getDayFactor() : 1f;
            }
            // Light at the torso, matching the body pass's sample point.
            float bright = ItemDrops.sampleBrightness(handWorld, handLight,
                    handDay, p.x, p.y + 1.2, p.z);
            if (mainHand != null)
                drawHeldItem(p, mainHand, p.handRx, p.handRy, p.handRz, camX, camY, camZ, bright);
            if (offHand != null)
                drawHeldItem(p, offHand, p.handLx, p.handLy, p.handLz, camX, camY, camZ, bright);
        }
        if (handsReady) WorldQuads.end();
    }

    /** One held stack at a hand attach point: body yaw like the model, then
     *  into the hand with a slight forward push. Block items stay axis-
     *  aligned; flat icons tilt forward a touch so they read as gripped. */
    private void drawHeldItem(Player p, ItemStack stack, float hx, float hy, float hz,
                              double camX, double camY, double camZ, float brightness) {
        // The old GL stack: translate(player) * rotateY(yaw) * translate(hand),
        // plus a forward tilt for flat icons. Same convention PlayerRenderer
        // uses for the body yaw.
        HELD_MAT.identity()
                .translate((float) (p.x - camX), (float) (p.y - camY), (float) (p.z - camZ))
                .rotateY((float) Math.toRadians(p.bodyYaw)) // hand rides the body, not the head
                .translate(hx, hy, hz - 0.10f);
        if (stack.material().block() == null) // flat icon (same branch drawStack takes)
            HELD_MAT.rotateX((float) Math.toRadians(-20f));
        ItemDrops.drawStack(stack, 0.15f, 0.20f, brightness, HELD_MAT);
    }

    private static float wrapDeg(float d) {
        while (d > 180f) d -= 360f;
        while (d < -180f) d += 360f;
        return d;
    }
}
