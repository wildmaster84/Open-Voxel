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
import net.openvoxel.engine.world.block.Block;

public final class RemotePlayers {
    private static final Matrix4f HELD_MAT = new Matrix4f();

    private static final float HEAD_YAW_MARGIN = 55f;

    public static final class Player {
        public final String uuid;
        public final String username;
        public final PlayerEntity entity = new PlayerEntity();
        { entity.autoIntegrate = false; } // position comes from the network not server
        final PlayerRenderer renderer = new PlayerRenderer();
        volatile double tx, ty, tz;
        volatile float tyaw, tpitch;
        double x, y, z;
        float yaw, pitch;
        float bodyYaw, headYaw;
        boolean bodyYawInit;
        float walkPhase, walkAmount;
        volatile int poseFlags;
        boolean appearanceLoaded;

        volatile float handRx = -0.375f, handRy = 0.75f, handRz = 0f;
        volatile float handLx =  0.375f, handLy = 0.75f, handLz = 0f;

        Player(String uuid, String username) {
            this.uuid = uuid;
            this.username = username;
            entity.uuid = uuid;
            entity.username = username;
        }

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
                if (minY == Float.MAX_VALUE) continue;
                if (right) { handRx = part.px; handRy = minY; handRz = part.pz; }
                else       { handLx = part.px; handLy = minY; handLz = part.pz; }
            }
        }
    }

    private final Map<String, Player> players = new ConcurrentHashMap<>();
    private final Map<Integer, Player> byEntityId = new ConcurrentHashMap<>();
    private final Queue<PlayerRenderer> disposeQueue = new ConcurrentLinkedQueue<>();
    private World world;

    public void attachWorld(World w) { this.world = w; }

    public void detachWorld() {
        if (world != null) for (Player p : players.values()) world.removeEntity(p.entity.entityId);
        this.world = null;
    }

    public Player add(String uuid, String username) {
        Player existing = players.get(uuid);
        if (existing != null) return existing;
        Player p = new Player(uuid, username);
        players.putIfAbsent(uuid, p);
        Player added = players.get(uuid);
        if (world != null) {
            added.entity.position.set(p.tx, p.ty, p.tz);
            world.addEntity(added.entity);
        }
        return added;
    }

    public Player get(String uuid) { return players.get(uuid); }

    public void bindEntityId(String uuid, int entityId) {
        if (entityId == 0) return;
        Player p = players.get(uuid);
        if (p != null) byEntityId.put(entityId, p);
    }

    public Player getByEntityId(int entityId) { return byEntityId.get(entityId); }

    public void remove(String uuid) {
        Player p = players.remove(uuid);
        if (p != null) {
            byEntityId.values().removeIf(other -> other == p);
            if (world != null) world.removeEntity(p.entity.entityId);
            disposeQueue.add(p.renderer);
        }
    }
    public void clear() {
        for (Player p : players.values()) p.renderer.dispose();
        players.clear();
        byEntityId.clear();
    }
    public void updateState(String uuid, double x, double y, double z, float yaw, float pitch) {
        updateState(uuid, x, y, z, yaw, pitch, 0);
    }

    public void updateState(String uuid, double x, double y, double z, float yaw, float pitch, int flags) {
        Player p = players.get(uuid);
        if (p == null) return;
        applyState(p, x, y, z, yaw, pitch, flags);
    }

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
        p.entity.position.set(x, y, z);
        p.entity.yaw = yaw; p.entity.pitch = pitch;
        double dx = p.tx - p.x, dy = p.ty - p.y, dz = p.tz - p.z;
        if (dx * dx + dy * dy + dz * dz > 100.0) {
            p.x = p.tx; p.y = p.ty; p.z = p.tz;
            p.yaw = p.tyaw; p.pitch = p.tpitch;
            p.bodyYaw = p.yaw; p.bodyYawInit = true;
        }
    }

    public void startSwing(String uuid) {
        Player p = players.get(uuid);
        if (p != null) p.renderer.triggerSwing();
    }

    public void startSwingById(int entityId) {
        Player p = byEntityId.get(entityId);
        if (p != null) p.renderer.triggerSwing();
    }

    public void render(float dt, Matrix4f projection, Matrix4f view) {
        for (PlayerRenderer r; (r = disposeQueue.poll()) != null;) r.dispose();

        float lerp = Math.min(1f, dt * 12f);
        Vector3d cam = VoxelEngine.getEngine().getCamera().getPosition();
        double camX = cam.x, camY = cam.y + Camera.EYE_OFFSET, camZ = cam.z;
        boolean handsReady = false;
        World handWorld = null;
        LightEngine handLight = null;
        float handDay = 1f;
        for (Player p : players.values()) {
            double dx = p.tx - p.x, dy = p.ty - p.y, dz = p.tz - p.z;
            float dist = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            p.x += dx * lerp;
            p.y += dy * lerp;
            p.z += dz * lerp;
            float dyaw = wrapDeg(p.tyaw - p.yaw);
            p.yaw += dyaw * lerp;
            p.pitch += (p.tpitch - p.pitch) * lerp;

            float moved = dist * lerp;
            float speed = moved / Math.max(dt, 1e-4f);
            float target = Math.min(1f, speed / 4.3f);
            p.walkAmount += (target - p.walkAmount) * Math.min(1f, dt * 8f);
            p.walkPhase += moved * 2.2f;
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
                    p.walkPhase, p.walkAmount, pose, (float) p.entity.scale, projection, view);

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
            float bright = ItemDrops.sampleBrightness(handWorld, handLight,
                    handDay, p.x, p.y + 1.2, p.z);
            if (mainHand != null)
                drawHeldItem(p, mainHand, p.handRx, p.handRy, p.handRz, camX, camY, camZ, bright);
            if (offHand != null)
                drawHeldItem(p, offHand, p.handLx, p.handLy, p.handLz, camX, camY, camZ, bright);
        }
        if (handsReady) WorldQuads.end();
    }

    private void drawHeldItem(Player p, ItemStack stack, float hx, float hy, float hz,
                              double camX, double camY, double camZ, float brightness) {

        HELD_MAT.identity()
                .translate((float) (p.x - camX), (float) (p.y - camY), (float) (p.z - camZ))
                .rotateY((float) Math.toRadians(p.bodyYaw))
                .translate(hx, hy, hz - 0.10f);
        if (stack.material().block() == null)
            HELD_MAT.rotateX((float) Math.toRadians(-20f));
        ItemDrops.drawStack(stack, 0.15f, 0.20f, brightness, HELD_MAT);
    }

    private static float wrapDeg(float d) {
        while (d > 180f) d -= 360f;
        while (d < -180f) d += 360f;
        return d;
    }
}
