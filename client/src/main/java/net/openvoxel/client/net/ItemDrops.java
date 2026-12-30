package net.openvoxel.client.net;

import net.openvoxel.engine.entity.FallingBlockEntity;
import net.openvoxel.engine.entity.Entity;
import net.openvoxel.engine.entity.ItemEntity;
import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.rendering.Texture;
import net.openvoxel.engine.rendering.WorldQuads;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.model.BlockModel;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3d;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.light.LightEngine;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.Block;

public final class ItemDrops {
    private final Map<Integer, Tracked> drops = new ConcurrentHashMap<>();

    private static final float CUBE_HALF = 0.125f;
    private static final float QUAD_HALF = 0.15f;

    private static final class Tracked {
        final ItemEntity entity;
        float restAge;
        Tracked(ItemEntity e) { this.entity = e; }
    }

    public void onSpawn(int entityId, double x, double y, double z,
                        double vx, double vy, double vz, ItemStack stack) {
        if (stack == null) return; // unknown material on the wire; nothing to show
        ItemEntity e = new ItemEntity(stack);
        e.entityId = entityId;
        e.position.set(x, y, z);
        e.velocity.set(vx, vy, vz);
        drops.put(entityId, new Tracked(e));
    }

    public void onVelocity(int entityId, double vx, double vy, double vz) {
        Tracked t = drops.get(entityId);
        if (t != null) {
            t.entity.velocity.set(vx, vy, vz);
            t.entity.landed = false;
        }
    }

    public void onRemove(int entityId) {
        drops.remove(entityId);
    }

    public void clear() { drops.clear(); }

    public void render(float dt, Matrix4f projection, Matrix4f view) {
        if (drops.isEmpty()) return;

        World world = VoxelEngine.getEngine().getWorld();
        LightEngine lightEngine = VoxelEngine.getLightEngine();
        float dayFactor = VoxelEngine.getEngine().getRenderer() != null
                ? VoxelEngine.getEngine().getRenderer().getDayFactor() : 1f;
        Vector3d cam = VoxelEngine.getEngine().getCamera().getPosition();
        double camX = cam.x, camY = cam.y + Camera.EYE_OFFSET, camZ = cam.z;

        WorldQuads.begin(projection, view);

        for (Tracked t : drops.values()) {
            ItemEntity e = t.entity;
            e.integrate(world, dt);

            float brightness = sampleBrightness(world, lightEngine, dayFactor,
                    e.position.x, e.position.y, e.position.z);

            net.openvoxel.engine.particles.ParticleEngine.ambientFromNbt(
                    e.stack().data(), e.position.x, e.position.y + 0.3, e.position.z, dt);
            net.openvoxel.engine.audio.SoundEngine.ambientFromNbt(
                    e.stack().data(), "drop:" + e.entityId,
                    e.position.x, e.position.y + 0.3, e.position.z, dt);

            float lift = CUBE_HALF;
            float spin = 0f;
            if (e.landed || e.floatState == Entity.FLOAT_RESTING) {
                t.restAge += dt;
                float phase = (e.entityId & 15) * 0.7f;
                spin = t.restAge * (90f + phase * 6f);
                lift += (float) Math.sin(t.restAge * (2f + phase * 0.1f)) * 0.05f;
            } else {
                t.restAge = 0f;
            }
            TMP_MAT.identity()
                    .translate((float) (e.position.x - camX),
                            (float) (e.position.y - camY),
                            (float) (e.position.z - camZ))
                    .rotateY((float) Math.toRadians(spin))
                    .translate(0f, lift, 0f);
            drawStack(e.stack(), CUBE_HALF, QUAD_HALF, brightness, TMP_MAT);
        }
        WorldQuads.end();
    }

    static void drawStack(ItemStack stack, float cubeHalf, float quadHalf, float brightness,
                          Matrix4f m) {
        Block block = stack.material().block();
        if (block != null) {
            BlockModel model = block.model(0L);
            if (model != null) drawModel(model, cubeHalf, brightness, m);
            else drawMiniCube(block, cubeHalf, brightness, m);
        } else {
            Texture tex = itemTexture(stack.material().texturePath());
            if (tex != null) drawFlatItem(tex, quadHalf, brightness, stack.color(-1), m);
        }
    }

    private static final float[] FACE_SHADE = { 1.0f, 0.5f, 0.6f, 0.6f, 0.8f, 0.8f };
    private static final float[] UV_MODEL = new float[8];
    private static final int[] QUAD_CORNERS = { 0, 1, 2, 5 };

    static void drawModel(BlockModel model, float half, float brightness, Matrix4f m) {
        float scale = half * 2f;
        for (int q = 0; q < model.quads.length; q++) {
            Texture tex = model.textures.length > q ? model.textures[q] : null;
            if (tex == null) continue;
            float[] v = model.quads[q];
            for (int i = 0; i < 4; i++) {
                int o = QUAD_CORNERS[i] * 5;
                corner(m, (v[o] - 0.5f) * scale,
                          (v[o + 1] - 0.5f) * scale,
                          (v[o + 2] - 0.5f) * scale, C, i * 3);
                UV_MODEL[i * 2] = v[o + 3];
                UV_MODEL[i * 2 + 1] = v[o + 4];
            }
            int face = model.quadFaces[q];
            float shade = (face >= 0 && face < 6) ? FACE_SHADE[face] : 1f;
            float b = brightness * shade;
            WorldQuads.quad(tex, C, UV_MODEL, b, b, b, 1f, tex.hasTransparency());
        }
    }

    static void drawMiniCube(Block type, float half, float brightness, Matrix4f m) {
        float h = half;
        face(type, 0, brightness, 1.0f, m, // Top (+Y)
                -h,  h, -h,   h,  h, -h,   h,  h,  h,  -h,  h,  h);
        face(type, 1, brightness, 0.5f, m, // Bottom (-Y)
                -h, -h,  h,   h, -h,  h,   h, -h, -h,  -h, -h, -h);
        face(type, 4, brightness, 0.6f, m, // North (-Z)
                 h, -h, -h,   h,  h, -h,  -h,  h, -h,  -h, -h, -h);
        face(type, 5, brightness, 0.6f, m, // South (+Z)
                -h, -h,  h,  -h,  h,  h,   h,  h,  h,   h, -h,  h);
        face(type, 2, brightness, 0.8f, m, // West (-X)
                -h, -h, -h,  -h,  h, -h,  -h,  h,  h,  -h, -h,  h);
        face(type, 3, brightness, 0.8f, m, // East (+X)
                 h, -h,  h,   h,  h,  h,   h,  h, -h,   h, -h, -h);
    }

    private static void face(Block type, int faceIdx, float brightness, float shade, Matrix4f m,
                             float x1, float y1, float z1,
                             float x2, float y2, float z2,
                             float x3, float y3, float z3,
                             float x4, float y4, float z4) {
        Texture tex = type.getTextureForFace(faceIdx);
        if (tex == null) tex = type.getTextureForFace(0);
        if (tex == null) return;
        corner(m, x1, y1, z1, C, 0);
        corner(m, x2, y2, z2, C, 3);
        corner(m, x3, y3, z3, C, 6);
        corner(m, x4, y4, z4, C, 9);
        float v = brightness * shade;
        if (faceIdx <= 1) {
            UV_TB[0] = 0; UV_TB[1] = 1;
            UV_TB[2] = 0; UV_TB[3] = 0;
            UV_TB[4] = 1; UV_TB[5] = 0;
            UV_TB[6] = 1; UV_TB[7] = 1;
        } else {
            UV_TB[0] = 0; UV_TB[1] = 0;
            UV_TB[2] = 0; UV_TB[3] = 1;
            UV_TB[4] = 1; UV_TB[5] = 1;
            UV_TB[6] = 1; UV_TB[7] = 0;
        }
        WorldQuads.quad(tex, C, UV_TB, v, v, v, 1f, tex.hasTransparency());
    }

    static void drawFlatItem(Texture tex, float half, float brightness, int rgb, Matrix4f m) {
        float r = 1f, g = 1f, b = 1f;
        if (rgb >= 0) {
            r = ((rgb >> 16) & 0xFF) / 255f;
            g = ((rgb >> 8) & 0xFF) / 255f;
            b = (rgb & 0xFF) / 255f;
        }
        float h = half;
        corner(m, -h, -h, 0, C, 0);
        corner(m,  h, -h, 0, C, 3);
        corner(m,  h,  h, 0, C, 6);
        corner(m, -h,  h, 0, C, 9);
        UV_FLAT[0] = 0; UV_FLAT[1] = 0;
        UV_FLAT[2] = 1; UV_FLAT[3] = 0;
        UV_FLAT[4] = 1; UV_FLAT[5] = 1;
        UV_FLAT[6] = 0; UV_FLAT[7] = 1;
        WorldQuads.quad(tex, C, UV_FLAT, brightness * r, brightness * g, brightness * b, 1f, true);
        corner(m,  h, -h, 0, C, 0);
        corner(m, -h, -h, 0, C, 3);
        corner(m, -h,  h, 0, C, 6);
        corner(m,  h,  h, 0, C, 9);
        WorldQuads.quad(tex, C, UV_FLAT, brightness * r, brightness * g, brightness * b, 1f, true);
    }

    private static final Matrix4f TMP_MAT = new Matrix4f();
    private static final Vector3f TMP_VEC = new Vector3f();
    private static final float[] C = new float[12];
    private static final float[] UV_TB = new float[8];
    private static final float[] UV_FLAT = new float[8];

    private static void corner(Matrix4f m, float x, float y, float z, float[] out, int i) {
        TMP_VEC.set(x, y, z);
        m.transformPosition(TMP_VEC);
        out[i] = TMP_VEC.x;
        out[i + 1] = TMP_VEC.y;
        out[i + 2] = TMP_VEC.z;
    }

    static float sampleBrightness(World world, LightEngine lightEngine, float dayFactor,
                                  double x, double y, double z) {
        int bx = (int) Math.floor(x);
        int by = (int) Math.floor(y);
        int bz = (int) Math.floor(z);
        float sky = 0f, block = 0f;
        if (world != null && lightEngine != null) {
            sky = lightEngine.sampleSkyLight01(world, bx, by, bz, dayFactor);
            block = lightEngine.sampleBlockLight01(world, bx, by, bz);
        }
        return Math.max(Math.max(sky, block), 0.15f);
    }

    private static final Map<String, Texture> ITEM_TEXTURES = new ConcurrentHashMap<>();
    private static final Set<String> FAILED_TEXTURES = ConcurrentHashMap.newKeySet();

    static Texture itemTexture(String path) {
        if (path == null || FAILED_TEXTURES.contains(path)) return null;
        Texture t = ITEM_TEXTURES.get(path);
        if (t != null) return t;
        try {
            t = new Texture(path);
        } catch (RuntimeException e) {
            FAILED_TEXTURES.add(path);
            System.out.println("[items] no icon texture '" + path + "': " + e.getMessage());
            return null;
        }
        Texture prev = ITEM_TEXTURES.putIfAbsent(path, t);
        return prev != null ? prev : t;
    }
}
