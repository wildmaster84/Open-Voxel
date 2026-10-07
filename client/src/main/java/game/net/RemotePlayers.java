package game.net;

import engine.character.PlayerRenderer;
import engine.entity.PlayerEntity;
import engine.rendering.Texture;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Remote player tracking + rendering. The net reader thread updates
 * targets; the render thread lerps current positions toward them and draws
 * each player through their own PlayerRenderer (own VBO + skin/model).
 * Appearance (skin + optional custom model) is fetched per uuid from the
 * auth server by AppearanceLoader on first sight.
 */
public final class RemotePlayers {

    public static final class Player {
        public final String uuid;
        public final String username;
        /** Entity view of this remote player — position/rotation state in the
         *  World's entity list (server-assigned id once the server sends one). */
        public final PlayerEntity entity = new PlayerEntity();
        final PlayerRenderer renderer = new PlayerRenderer();
        // Targets written by the net thread; current lerped on render thread.
        volatile float tx, ty, tz, tyaw, tpitch;
        float x, y, z, yaw, pitch;
        float walkPhase, walkAmount;
        volatile int poseFlags;
        boolean appearanceLoaded;

        Player(String uuid, String username) {
            this.uuid = uuid;
            this.username = username;
            entity.uuid = uuid;
            entity.username = username;
        }
    }

    private final Map<String, Player> players = new ConcurrentHashMap<>();
    private engine.world.World world; // set on world join; entity registry

    /** Called by NetClient when the client enters a remote world. */
    public void attachWorld(engine.world.World w) { this.world = w; }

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
    public void remove(String uuid) {
        Player p = players.remove(uuid);
        if (p != null) {
            if (world != null) world.removeEntity(p.entity.entityId);
            p.renderer.dispose();
        }
    }
    public void clear() {
        for (Player p : players.values()) p.renderer.dispose();
        players.clear();
    }
    /** Net-thread: position + view update for one player. */
    public void updateState(String uuid, float x, float y, float z, float yaw, float pitch) {
        updateState(uuid, x, y, z, yaw, pitch, 0);
    }

    public void updateState(String uuid, float x, float y, float z, float yaw, float pitch, int flags) {
        Player p = players.get(uuid);
        if (p == null) return;
        p.tx = x; p.ty = y; p.tz = z; p.tyaw = yaw; p.tpitch = pitch;
        p.poseFlags = flags;
        p.entity.position.set(x, y, z); // entity state = server-authoritative target
        p.entity.yaw = yaw; p.entity.pitch = pitch;
    }

    /** Net-thread: play the interact arm swing on one player. */
    public void startSwing(String uuid) {
        Player p = players.get(uuid);
        if (p != null) p.renderer.triggerSwing();
    }

    /** Render-thread: interpolate + draw everyone. Call once per frame. */
    public void render(float dt, Matrix4f projection, Matrix4f view) {
        float lerp = Math.min(1f, dt * 12f); // ~80ms catch-up
        for (Player p : players.values()) {
            // Walk animation: distance moved since last frame drives the swing.
            float dx = p.tx - p.x, dy = p.ty - p.y, dz = p.tz - p.z;
            float dist = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            p.x += dx * lerp;
            p.y += dy * lerp;
            p.z += dz * lerp;
            float dyaw = wrapDeg(p.tyaw - p.yaw);
            p.yaw += dyaw * lerp;
            p.pitch += (p.tpitch - p.pitch) * lerp;

            // Walk cycle from the distance ACTUALLY moved this frame — using
            // the remaining gap (dist) over-advances the phase during lerp
            // catch-up, which made remote walking look comically fast.
            float moved = dist * lerp;
            float speed = moved / Math.max(dt, 1e-4f);
            float target = Math.min(1f, speed / 4.3f);
            p.walkAmount += (target - p.walkAmount) * Math.min(1f, dt * 8f);
            p.walkPhase += moved * 2.2f; // stride length in radians per block

            // Pose from the networked flags: crouch wins, then airborne,
            // then sprint; plain movement is the walk cycle.
            int f = p.poseFlags;
            int pose = (f & engine.net.Protocol.POSE_CROUCH) != 0 ? PlayerRenderer.POSE_CROUCH
                    : (f & engine.net.Protocol.POSE_AIRBORNE) != 0 ? PlayerRenderer.POSE_AIRBORNE
                    : (f & engine.net.Protocol.POSE_SPRINT) != 0 ? PlayerRenderer.POSE_RUN
                    : PlayerRenderer.POSE_NORMAL;

            // Head yaw = full view yaw; body follows when the difference is
            // large (same split the local player uses, simplified).
            float headYaw = p.yaw, bodyYaw = p.yaw;
            float diff = wrapDeg(headYaw - bodyYaw);
            if (Math.abs(diff) > 55f) bodyYaw = wrapDeg(bodyYaw + diff - 55f * Math.signum(diff));
            // pitch is head-only
            p.renderer.render(new Vector3f(p.x, p.y, p.z),
                    bodyYaw, wrapDeg(headYaw - bodyYaw), p.pitch,
                    p.walkPhase, p.walkAmount, pose, projection, view);
        }
    }

    private static float wrapDeg(float d) {
        while (d > 180f) d -= 360f;
        while (d < -180f) d += 360f;
        return d;
    }
}
