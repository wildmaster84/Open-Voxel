package net.openvoxel.engine.rendering;

import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.input.InputHandler;
import net.openvoxel.engine.rendering.FaceRenderer.FaceDirection;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.AbstractBlock;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;

import org.joml.Matrix4f;
import org.joml.FrustumIntersection;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import net.openvoxel.engine.world.block.Block;

public class Renderer {
    private final World world;
    private final Camera camera;

    private ShaderProgram shader;
    /** Discard-enabled variant for the cutout (foliage) and translucent passes. */
    private ShaderProgram cutoutShader;
    private ShaderProgram skyShader;
    private ShaderProgram overlayShader;

    private net.openvoxel.engine.gfx.GfxMesh skyMesh;
    private net.openvoxel.engine.gfx.GfxMesh overlayMesh;


    private final FloatBuffer matBuffer = MemoryUtil.memAllocFloat(16);
    private final Matrix4f tmpModel = new Matrix4f();

    /** Visible chunks collected during the scan, drawn grouped by texture. */
    private final java.util.ArrayList<ChunkMesh> visibleOpaque = new java.util.ArrayList<>(1024);
    private final java.util.ArrayList<ChunkMesh> visibleTrans = new java.util.ArrayList<>(256);
    private final java.util.ArrayList<ChunkMesh> visibleCutout = new java.util.ArrayList<>(256);
    private final DrawPlan opaquePlan = new DrawPlan();
    private final DrawPlan cutoutPlan = new DrawPlan();
    private final DrawPlan transPlan = new DrawPlan();
    private long drawPlanRevision;

    private static final class DrawGroup {
        Texture texture;
        final ArrayList<net.openvoxel.engine.gfx.GfxMesh> meshes = new ArrayList<>(64);
    }
    private static final class DrawPlan {
        final ArrayList<DrawGroup> groups = new ArrayList<>(4);
        int count, draws;
        long verts;
        long revision;
        void rebuild(List<ChunkMesh> visible, int kind, long rev) {
            for (int i = 0; i < count; i++) groups.get(i).meshes.clear();
            count = draws = 0; verts = 0; revision = rev;
            for (int mi = 0; mi < visible.size(); mi++) {
                ChunkMesh m = visible.get(mi);
                List<ChunkMesh.Batch> batches = kind == 2 ? m.transBatches()
                        : kind == 1 ? m.cutoutBatches() : m.opaqueBatches();
                for (int bi = 0; bi < batches.size(); bi++) {
                    ChunkMesh.Batch b = batches.get(bi);
                    if (b.vertexCount <= 0) continue;
                    int at = count;
                    if (kind == 2) { // consecutive runs only: preserve blending order
                        if (count > 0 && groups.get(count - 1).texture == b.texture) at = count - 1;
                    } else {
                        for (int i = 0; i < count; i++) if (groups.get(i).texture == b.texture) { at = i; break; }
                    }
                    if (at == count) {
                        if (groups.size() == count) groups.add(new DrawGroup());
                        groups.get(count).texture = b.texture;
                        count++;
                    }
                    groups.get(at).meshes.add(b.mesh);
                    verts += b.vertexCount; draws++;
                }
            }
        }
        void draw(int kind, ShaderProgram program) {
            net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
            RenderStats.frameVerts += verts;
            if (kind == 2) { RenderStats.frameVertsTrans += verts; RenderStats.transDraws += draws; }
            else {
                RenderStats.drawCalls += draws;
                if (kind == 1) RenderStats.frameVertsCutout += verts;
                else RenderStats.frameVertsOpaque += verts;
            }
            for (int i = 0; i < count; i++) {
                DrawGroup g = groups.get(i);
                ChunkMesh.bindForDraw(g.texture, program.handle());
                gfx.drawMeshBatch(ChunkMesh.PACKED, g.meshes, revision);
            }
        }
        void dispose() {
            net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
            for (DrawGroup g : groups) {
                gfx.releaseDrawBatch(g.meshes);
                g.meshes.clear(); g.texture = null;
            }
            groups.clear(); count = draws = 0; verts = 0;
        }
    }
    private final Matrix4f tmpProjView = new Matrix4f();
    private static final org.joml.Vector3f REL_PLAYER_POS =
            new org.joml.Vector3f(0f, (float) -Camera.EYE_OFFSET, 0f);
    private final FrustumIntersection tmpFrustum = new FrustumIntersection();
    private static final int[][] NB = {{0,-1},{0,1},{-1,0},{1,0}};
    private static final int[] OPP = {1, 0, 3, 2};
    private static final Block[] VALUES = BlockRegistry.all().toArray(new Block[0]);
    private final java.util.Set<Texture> seenAnimatedTextures =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    private final LongObjectHashMap<ChunkMesh> meshCache = new LongObjectHashMap<>(2048);

    // Dense mirror of meshCache for the per-frame scan. The scan visits
    // ~16.6k chunks in distance order, and a hash probe per chunk cost
    // 3.2ms/frame (measured scnSplit mesh=3.2) - random access into a
    // 13k-entry table. A 256x256 array indexed by (cx&255, cz&255) is
    // 512KB and sequential-ish; the loaded world at rd 64 spans 129
    // chunks, so two live chunks can never collide in it. The key
    // array guards against a stale slot from an evicted chunk.
    private static final int GRID = 256;
    private static final int GRID_MASK = GRID - 1;
    private final ChunkMesh[] meshGrid = new ChunkMesh[GRID * GRID];
    private final long[] meshGridKey = new long[GRID * GRID];
    // Dense copies of the mesh vertical bounds so the frustum test never
    // has to touch the (scattered) ChunkMesh objects for culled chunks.
    private final float[] gridMinY = new float[GRID * GRID];
    private final float[] gridMaxY = new float[GRID * GRID];

    // 8x8 chunk clusters in the toroidal grid. Bounds are recomputed only
    // on mesh publication/eviction, not on camera movement.
    private static final int REGION_SHIFT = 3;
    private static final int REGION_SIZE = 1 << REGION_SHIFT;
    private static final int REGION_GRID = GRID / REGION_SIZE;
    private final float[] regionMinY = new float[REGION_GRID * REGION_GRID];
    private final float[] regionMaxY = new float[REGION_GRID * REGION_GRID];
    private final boolean[] regionPresent = new boolean[REGION_GRID * REGION_GRID];
    private long meshRevision, visibleRevision = -1;
    private double visibleX, visibleY, visibleZ;
    private int visibleRadius;
    private final Matrix4f visibleProjectionView = new Matrix4f();
    private int visibleTested, visibleDrawn;
    private int buildRadius = -1, buildCamX, buildCamZ;
    private int[] buildOffsets = new int[0];
    private int buildCursor;
    private long nextBuildSearchNs;
    private int evictX = Integer.MIN_VALUE, evictZ, evictRadius = -1;
    private volatile long meshEpoch;
    private volatile boolean closing;

    private int regionIndex(int rx, int rz) {
        return ((rx & (REGION_GRID - 1)) * REGION_GRID) | (rz & (REGION_GRID - 1));
    }

    private void updateRegion(int cx, int cz) {
        int rx = cx >> REGION_SHIFT, rz = cz >> REGION_SHIFT;
        int ri = regionIndex(rx, rz);
        float lo = Float.POSITIVE_INFINITY, hi = Float.NEGATIVE_INFINITY;
        int gx = (rx << REGION_SHIFT) & GRID_MASK;
        int gz = (rz << REGION_SHIFT) & GRID_MASK;
        for (int x = gx; x < gx + REGION_SIZE; x++) {
            int i = x * GRID + gz;
            for (int z = 0; z < REGION_SIZE; z++, i++) {
                ChunkMesh m = meshGrid[i];
                if (m == null || !m.hasGeometry()) continue;
                lo = Math.min(lo, gridMinY[i]);
                hi = Math.max(hi, gridMaxY[i]);
            }
        }
        regionPresent[ri] = lo <= hi;
        regionMinY[ri] = lo;
        regionMaxY[ri] = hi;
    }

    private static int gridIndex(int cx, int cz) {
        return ((cx & GRID_MASK) << 8) | (cz & GRID_MASK);
    }
    private void gridPut(long key, ChunkMesh m) {
        int i = gridIndex((int) (key >> 32), (int) (key & 0xFFFFFFFFL));
        meshGrid[i] = m;
        meshGridKey[i] = key;
        gridMinY[i] = m.minY();
        gridMaxY[i] = m.maxY();
        meshRevision++;
        updateRegion((int)(key >> 32), (int)key);
    }
    private void gridRemove(long key) {
        int i = gridIndex((int) (key >> 32), (int) (key & 0xFFFFFFFFL));
        if (meshGridKey[i] == key) {
            meshGrid[i] = null;
            meshGridKey[i] = GRID_EMPTY_KEY;
            meshRevision++;
            updateRegion((int)(key >> 32), (int)key);
        }
    }
    private static final long GRID_EMPTY_KEY = Long.MIN_VALUE;
    private ChunkMesh gridGet(int cx, int cz, long key) {
        int i = gridIndex(cx, cz);
        return meshGridKey[i] == key ? meshGrid[i] : null;
    }
    private final ConcurrentLinkedQueue<PendingMesh> pendingUpdates = new ConcurrentLinkedQueue<>();

    public int getMeshCount() { return meshCache.size(); }
    public int getPendingMeshCount() { return pendingUpdates.size(); }
    private final ConcurrentLinkedQueue<PendingMesh> pendingEditUpdates = new ConcurrentLinkedQueue<>();

    private final LongOpenHashSet meshStates = new LongOpenHashSet();

    private final LongOpenHashSet dirtyAgainGen = new LongOpenHashSet();
    private final LongOpenHashSet dirtyAgainEdit = new LongOpenHashSet();

    private final Map<Long, int[]> uploadedLightVersions = new HashMap<>();

    private final AtomicInteger mesherThreadSeq = new AtomicInteger();
    private final ExecutorService mesherPool = Executors.newFixedThreadPool(
            Math.max(1, Math.min(8, (Runtime.getRuntime().availableProcessors() - 1) / 2)), r -> {
        Thread t = new Thread(r, "chunk-mesher-" + mesherThreadSeq.incrementAndGet());
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService editPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "chunk-edit-mesh");
        t.setDaemon(true);
        return t;
    });
    private final ChunkMesher mesher;

    private static final int MAX_UPLOADS_PER_FRAME = 6;

    private static final float DRAIN_BUDGET_MS = 1.0f;
    private static final int MAX_BUILDS_PER_FRAME = 2;
    private static final int MAX_PENDING_MESHES = 48;
    private final ConcurrentLinkedQueue<Long> deferredInvalidations = new ConcurrentLinkedQueue<>();
    private final Set<Long> deferredInvalidationSet = ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.Semaphore genMeshPermits =
            new java.util.concurrent.Semaphore(MAX_PENDING_MESHES);
    private long lastDrainNanos;
    private volatile int camChunkX, camChunkZ, renderRadiusCached;

    private final OutlineRenderer outline = new OutlineRenderer();
    private boolean showChunkBorders = false;
    private int frameCounter = 0;
    private float[] hoverVerts = null;
    private float[] borderVerts = null;

    private final net.openvoxel.engine.character.PlayerRenderer playerRenderer = new net.openvoxel.engine.character.PlayerRenderer();

    public net.openvoxel.engine.character.PlayerRenderer getPlayerRenderer() { return playerRenderer; }

    public void setExtraRenderHook(java.util.function.BiConsumer<org.joml.Matrix4f, org.joml.Matrix4f> hook) {
        this.extraRenderHook = hook;
    }
    private java.util.function.BiConsumer<org.joml.Matrix4f, org.joml.Matrix4f> extraRenderHook;
    private float walkPhase = 0f, walkAmount = 0f;
    private float stepDist = 0f;
    private static final float STEP_DIST = 2.2f;
    private double lastWalkPX = 0, lastWalkPZ = 0;
    private volatile int localPose = net.openvoxel.engine.character.PlayerRenderer.POSE_NORMAL;
    public void setLocalPose(int pose) { this.localPose = pose; }
    private boolean walkInit = false;
    private static final float HEAD_YAW_MARGIN = 55f;
    private float playerBodyYaw = 0f, playerHeadYaw = 0f;
    private boolean bodyYawInit = false;

    private static float wrapDeg(float d) {
        return ((d % 360f) + 540f) % 360f - 180f;
    }

    public void toggleChunkBorders() { showChunkBorders = !showChunkBorders; }

    private volatile float currentDayFactor = 1f;
    private net.openvoxel.engine.gfx.GfxMesh cloudMesh;
    private ShaderProgram cloudShader;
    private int cloudCoverBucket = -1, cloudAnchorX, cloudAnchorZ;
    private double cloudDrift;
    private int cloudVertexCount;
    private static final int CLOUD_CELL = 24;
    private static final int CLOUD_RADIUS = 14;
    private static final float CLOUD_Y = 192f;
    private static final float CLOUD_WIND = 1.2f;
    private static final int CLOUD_MAX_FLOATS =
            (2 * CLOUD_RADIUS + 1) * (2 * CLOUD_RADIUS + 1) * 42;
    private final float[] cloudVerts = new float[CLOUD_MAX_FLOATS];
    private java.nio.FloatBuffer cloudUploadBuf;

    private static final class PendingMesh {
        final long key;
        final int cx, cz;
        final ChunkMesher.Result result;
        final boolean genPermit;
        final Chunk source;
        final long epoch;
        PendingMesh(long key, int cx, int cz, ChunkMesher.Result result, boolean genPermit, Chunk source, long epoch) {
            this.key = key;
            this.cx = cx;
            this.cz = cz;
            this.result = result;
            this.genPermit = genPermit;
            this.source = source;
            this.epoch = epoch;
        }
    }

    public Renderer(World world, Camera camera) {
        this.world = world;
        this.camera = camera;
        this.mesher = new ChunkMesher(world, VoxelEngine.getLightEngine());
        net.openvoxel.engine.world.block.BlockRegistry.reloadTextures();

        setupGL();
        setupShaders();
        cacheUniforms();
        setupSkybox();
        setupUnderwaterOverlay();
        outline.init();

    }

    private static float dayAmount(float t) {
        double phase = t - 0.25;
        double c = Math.cos(2.0 * Math.PI * phase);
        return (float)((c + 1.0) * 0.5);
    }

    private void setupGL() {
        net.openvoxel.engine.gfx.Gfx.get().setClearColor(0.6f, 0.6f, 0.6f, 1.0f);
        net.openvoxel.engine.gfx.Gfx.get().setDepthTest(true);
    }

    private void setupShaders() {
        shader = new ShaderProgram(ShaderSources.CHUNK_VERT, ShaderSources.CHUNK_FRAG);
        cutoutShader = new ShaderProgram(ShaderSources.CHUNK_VERT, ShaderSources.CHUNK_FRAG_CUTOUT);
        cloudShader = new ShaderProgram(ShaderSources.CLOUD_VERT, ShaderSources.CLOUD_FRAG);
    }

    private void cacheUniforms() {
        shader.use();
        shader.uniform1i("blockTexture", 0);
        float edgeStrength = 0.16f;
        try {
            float value = Float.parseFloat(System.getProperty("openvoxel.blockEdgeStrength", "0.16"));
            if (Float.isFinite(value)) edgeStrength = Math.max(0f, Math.min(0.4f, value));
        } catch (NumberFormatException ignored) {}
        shader.uniform1f("uBlockEdgeStrength", edgeStrength);
        cutoutShader.use();
        cutoutShader.uniform1i("blockTexture", 0);
        net.openvoxel.engine.gfx.Gfx.get().useProgram(null);
    }

    private void setupSkybox() {
        float[] verts = {
            1,-1,-1,  1,-1, 1,  1, 1, 1,   1,-1,-1,  1, 1, 1,  1, 1,-1,
           -1,-1,-1, -1, 1, 1, -1,-1, 1,  -1,-1,-1, -1, 1,-1, -1, 1, 1,
           -1, 1,-1,  1, 1, 1,  1, 1,-1,  -1, 1,-1, -1, 1, 1,  1, 1, 1,
           -1,-1,-1,  1,-1,-1,  1,-1, 1,  -1,-1,-1,  1,-1, 1, -1,-1, 1,
           -1,-1, 1, -1, 1, 1,  1, 1, 1,  -1,-1, 1,  1, 1, 1,  1,-1, 1,
           -1,-1,-1,  1, 1,-1, -1, 1,-1,  -1,-1,-1,  1,-1,-1,  1, 1,-1
        };

        skyShader = new ShaderProgram(ShaderSources.SKY_VERT, ShaderSources.SKY_FRAG);

        skyMesh = net.openvoxel.engine.gfx.Gfx.get().createMesh(new int[]{3}, false);
        FloatBuffer buf = MemoryUtil.memAllocFloat(verts.length);
        buf.put(verts).flip();
        net.openvoxel.engine.gfx.Gfx.get().uploadMeshData(skyMesh, buf, verts.length);
        MemoryUtil.memFree(buf);
    }

    private void setupUnderwaterOverlay() {
        float[] verts = { -1f, -1f,   3f, -1f,   -1f, 3f };
        overlayMesh = net.openvoxel.engine.gfx.Gfx.get().createMesh(new int[]{2}, false);
        java.nio.FloatBuffer fb = org.lwjgl.BufferUtils.createFloatBuffer(verts.length);
        fb.put(verts).flip();
        net.openvoxel.engine.gfx.Gfx.get().uploadMeshData(overlayMesh, fb, verts.length);

        overlayShader = new ShaderProgram(ShaderSources.OVERLAY_VERT, ShaderSources.OVERLAY_FRAG);
    }

    public void tick(float dt) {
        SkyState.tick(dt);

        {
            org.joml.Vector3d pos = camera.getPosition();
            if (!walkInit) { lastWalkPX = pos.x; lastWalkPZ = pos.z; walkInit = true; }
            double dx = pos.x - lastWalkPX, dz = pos.z - lastWalkPZ;
            lastWalkPX = pos.x; lastWalkPZ = pos.z;
            float speed = (float) (Math.sqrt(dx * dx + dz * dz) / Math.max(dt, 1e-4f));
            walkPhase += speed * dt * 2.2f;
            float target = Math.min(1f, speed / 4.3f);
            walkAmount += (target - walkAmount) * Math.min(1f, dt * 10f);

            stepDist += Math.sqrt(dx * dx + dz * dz);
            if (stepDist >= STEP_DIST && walkAmount > 0.3f) {
                stepDist = 0f;
                net.openvoxel.engine.world.AbstractBlock under =
                        world.getBlock((int) Math.floor(pos.x),
                                (int) Math.floor(pos.y - Camera.EYE_OFFSET - 0.01),
                                (int) Math.floor(pos.z));
                if (under != null && under.getBlock() != null
                        && under.getBlock() != BlockRegistry.AIR) {
                    net.openvoxel.engine.audio.SoundEngine.play(
                            "block." + under.getBlock().soundGroup() + ".step",
                            pos.x, pos.y, pos.z);
                }
            }

            float camYaw = -camera.getYaw();
            if (!bodyYawInit) { playerBodyYaw = camYaw; bodyYawInit = true; }
            float diff = wrapDeg(camYaw - playerBodyYaw);
            float follow = Math.min(1f, dt * 8f);
            if (walkAmount > 0.3f) {
                playerBodyYaw += diff * follow;
            } else if (Math.abs(diff) > HEAD_YAW_MARGIN) {
                float targetYaw = camYaw - HEAD_YAW_MARGIN * Math.signum(diff);
                playerBodyYaw += wrapDeg(targetYaw - playerBodyYaw) * follow;
            }
            playerHeadYaw = wrapDeg(camYaw - playerBodyYaw);
        }

        java.util.Set<Texture> seen = seenAnimatedTextures;
        seen.clear();
        for (Block type : VALUES) {
            type.forEachTexture(tex -> {
                if (tex instanceof AnimatedTexture && seen.add(tex)) {
                    ((AnimatedTexture) tex).update(dt);
                }
            });
        }

        net.openvoxel.engine.particles.ParticleEngine.tick(world, currentDayFactor, dt);
        net.openvoxel.engine.particles.Weather.emitAround(camera, world, currentDayFactor, dt);
        net.openvoxel.engine.particles.BlockAmbience.emitAround(camera, world, dt);
        net.openvoxel.engine.audio.SoundEngine.update(camera, dt);
    }

    public void render(InputHandler input) {
        BlockTextureArray.ensureReady();
        RenderStats.beginFrame();
        long t0 = System.nanoTime();
        int cameraChunkX = (int) Math.floor(camera.getPosition().x) >> 4;
        int cameraChunkZ = (int) Math.floor(camera.getPosition().z) >> 4;
        int renderRadius = camera.getRenderDistance();
        this.camChunkX = cameraChunkX;
        this.camChunkZ = cameraChunkZ;
        this.renderRadiusCached = renderRadius;

        net.openvoxel.engine.gfx.Gfx.get().clear(true, true);

        shader.use();

        Matrix4f projection = camera.getProjectionMatrix();
        Matrix4f view = camera.getViewMatrix();

        projection.mul(view, tmpProjView);
        FrustumIntersection frustum = tmpFrustum;
        frustum.set(tmpProjView);
        matBuffer.clear(); tmpProjView.get(matBuffer);
        shader.uniformMatrix4("projectionView", matBuffer);

        float day = dayAmount(SkyState.timeOfDay01());
        float overcast = SkyState.cloudCover();
        float effDay = day * (1f - 0.35f * overcast);
        currentDayFactor = effDay;
        shader.uniform1f("uDayFactor", effDay);

        // glUniform* writes to the CURRENTLY BOUND program, so the cutout
        // shader's uniforms must be set while it is bound.
        cutoutShader.use();
        matBuffer.clear(); tmpProjView.get(matBuffer);
        cutoutShader.uniformMatrix4("projectionView", matBuffer);
        cutoutShader.uniform1f("uDayFactor", effDay);
        shader.use();
        RenderStats.ms[RenderStats.SKY] = (System.nanoTime() - t0) / 1_000_000f;

        long tDrain0 = System.nanoTime();
        long tDrain1 = tDrain0;

        boolean editsPending = !pendingEditUpdates.isEmpty();

        if (editsPending || (!pendingUpdates.isEmpty() || !deferredInvalidations.isEmpty())
                && tDrain0 - lastDrainNanos >= 3_000_000L) {
        lastDrainNanos = tDrain0;
        int invalidated = 0;
        int uploads = 0;
        while (uploads < MAX_UPLOADS_PER_FRAME) {
            if (uploads > 0
                    && (System.nanoTime() - tDrain0) / 1_000_000f >= DRAIN_BUDGET_MS) {
                break;
            }
            PendingMesh pm = pendingEditUpdates.poll();
            if (pm == null) pm = pendingUpdates.poll();
            if (pm == null) break;
            uploads++;
            if (pm.epoch != meshEpoch || pm.source != world.getChunkIfLoaded(pm.cx, pm.cz)
                    || Math.abs((long)pm.cx - cameraChunkX) > renderRadius + 2L
                    || Math.abs((long)pm.cz - cameraChunkZ) > renderRadius + 2L) {
                discardPending(pm);
                if (pm.epoch == meshEpoch) {
                    meshStates.remove(pm.key);
                    dirtyAgainGen.remove(pm.key);
                    dirtyAgainEdit.remove(pm.key);
                }
                continue;
            }
            ChunkMesh mesh = null;
            boolean arraysReleased = false, permitReleased = false;
            try {

            long tUp0 = System.nanoTime();
            ChunkMesh oldMesh = meshCache.get(pm.key);
            mesh = new ChunkMesh();
            for (ChunkMesher.Piece piece : pm.result.opaque) mesh.addOpaque(piece.texture, piece.verts);
            for (ChunkMesher.Piece piece : pm.result.cutout) mesh.addCutout(piece.texture, piece.verts);
            for (ChunkMesher.Piece piece : pm.result.translucent) mesh.addTranslucent(piece.texture, piece.verts);
            mesh.setBounds(pm.result.minY, pm.result.maxY);
            mesh.setSolid(pm.result.solid);
            mesh.blockVersionAtBuild = pm.result.blockVersionAtBuild;

            // Publish the new mesh before retiring the old one. A failed
            // upload cannot make a previously rendered chunk disappear.
            meshCache.put(pm.key, mesh);
            gridPut(pm.key, mesh);
            if (oldMesh != null) oldMesh.delete();
            ChunkMesher.releaseMeshArrays(pm.result);
            arraysReleased = true;
            if (pm.genPermit) genMeshPermits.release();
            permitReleased = true;
            float upMs = (System.nanoTime() - tUp0) / 1_000_000f;
            RenderStats.drainUpMs += upMs;
            RenderStats.drainUpMaxMs = Math.max(RenderStats.drainUpMaxMs, upMs);
            RenderStats.drainUploads++;
            meshStates.remove(pm.key);
            consumeDirtyAgain(pm.key, pm.cx, pm.cz);

            for (int i = 0; i < 4; i++) {
                Chunk nb = world.getChunkIfLoaded(pm.cx + NB[i][0], pm.cz + NB[i][1]);
                int seen = pm.result.neighborLightVersions[i];
                int seenBlocks = pm.result.neighborBlockVersions[i];
                if ((nb == null && (seen != -1 || seenBlocks != -1))
                        || (nb != null && (nb.skylightVersion() != seen
                                || nb.blockVersion() != seenBlocks))) {
                    invalidateChunk(pm.cx, pm.cz);
                    invalidated++;
                    break;
                }
            }

            // A diagonal arrival/change may affect real edges at chunk
            // corners. Track that at mesh publication, never per frame.
            for (int i=0;i<4;i++) {
                int[] d=ChunkMesher.DIAGONALS[i];
                Chunk nb=world.getChunkIfLoaded(pm.cx+d[0],pm.cz+d[1]);
                if (ChunkMesher.edgeNeighborVersion(nb)!=pm.result.diagonalBlockVersions[i]) {
                    invalidateChunk(pm.cx,pm.cz);
                    invalidated++;
                    break;
                }
            }
            int[] selfRec = new int[12];
            System.arraycopy(pm.result.neighborLightVersions, 0, selfRec, 0, 4);
            System.arraycopy(pm.result.neighborBlockVersions, 0, selfRec, 4, 4);
            System.arraycopy(pm.result.diagonalBlockVersions, 0, selfRec, 8, 4);
            uploadedLightVersions.put(pm.key, selfRec);
            Chunk self = world.getChunkIfLoaded(pm.cx, pm.cz);
            int selfVersion = (self != null) ? self.skylightVersion() : -1;
            int selfBlockVersion = (self != null) ? self.blockVersion() : -1;
            for (int i = 0; i < 4; i++) {
                long nKey = pack(pm.cx + NB[i][0], pm.cz + NB[i][1]);
                int[] rec = uploadedLightVersions.get(nKey);
                if (rec == null) continue;
                if (rec[OPP[i]] != selfVersion || rec[4 + OPP[i]] != selfBlockVersion) {
                    invalidateChunk(pm.cx + NB[i][0], pm.cz + NB[i][1]);
                    invalidated++;
                }
            }
            for (int i=0;i<4;i++) {
                int[] d=ChunkMesher.DIAGONALS[i];
                int[] rec=uploadedLightVersions.get(pack(pm.cx+d[0],pm.cz+d[1]));
                if (rec!=null && rec.length>=12 && rec[8+3-i]!=ChunkMesher.edgeNeighborVersion(self)) {
                    invalidateChunk(pm.cx+d[0],pm.cz+d[1]);
                    invalidated++;
                }
            }
            } catch (Throwable t) {

                System.err.println("[renderer] drain iteration FAILED for chunk "
                        + pm.cx + "," + pm.cz + "; recovering");
                t.printStackTrace();
                try {

                    if (mesh != null && meshCache.get(pm.key) != mesh) mesh.delete();
                } catch (Throwable ignored) { }
                if (pm.genPermit && !permitReleased) {
                    try { genMeshPermits.release(); } catch (Throwable ignored) { }
                }
                if (!arraysReleased) {
                    try { ChunkMesher.releaseMeshArrays(pm.result); } catch (Throwable ignored) { }
                }
                meshStates.remove(pm.key);
                if (deferredInvalidationSet.add(pm.key)) deferredInvalidations.add(pm.key);
            }
        }
        int deferredBudget = Math.min(64, deferredInvalidationSet.size());
        while (deferredBudget-- > 0 && genMeshPermits.availablePermits() > 0
                && System.nanoTime() - tDrain0 < 2_000_000L) {
            Long key = deferredInvalidations.poll();
            if (key == null) break;
            long k = key;
            int dcx = (int) (k >>> 32);
            int dcz = (int) k;
            Chunk dchunk = world.getChunkIfLoaded(dcx, dcz);
            if (dchunk == null) { deferredInvalidationSet.remove(k); continue; }
            if (!neighborsReady(dcx, dcz)) {

                deferredInvalidations.add(key);
                continue;
            }
            if (!meshStates.add(k)) {
                dirtyAgainGen.add(k);
                deferredInvalidationSet.remove(k);
                continue;
            }
            if (!submitMeshBuild(dcx, dcz, dchunk, false)) {
                meshStates.remove(k);
                deferredInvalidations.add(key);
                break;
            }
            deferredInvalidationSet.remove(k);
        }
        tDrain1 = System.nanoTime();
        RenderStats.ms[RenderStats.DRAIN] = (tDrain1 - tDrain0) / 1_000_000f;
        RenderStats.genInvalidated = invalidated;
        }

        int pendingNow = MAX_PENDING_MESHES - genMeshPermits.availablePermits();
        if (!pendingEditUpdates.isEmpty()) pendingNow += pendingEditUpdates.size();
        RenderStats.genQueue = pendingNow;
        int buildsThisFrame = 0;

        org.joml.Vector3d camPos = camera.getPosition();
        double camX = camPos.x, camY = camPos.y, camZ = camPos.z;
        // Chunk offsets now live in the vertex (chunkXZ); the uniform carries
        // only the camera's chunk index + eye-relative Y, set once per frame.
        shader.uniform3f("uChunkOffset", cameraChunkX,
                (float) -(camY + Camera.EYE_OFFSET), cameraChunkZ);
        shader.uniform4f("uCamFrac",
                (float) (camX - cameraChunkX * (double) Chunk.SIZE),
                (float) (camZ - cameraChunkZ * (double) Chunk.SIZE), 0f, 0f);
        cutoutShader.use();
        cutoutShader.uniform3f("uChunkOffset", cameraChunkX,
            (float) -(camY + Camera.EYE_OFFSET), cameraChunkZ);
        cutoutShader.uniform4f("uCamFrac",
            (float) (camX - cameraChunkX * (double) Chunk.SIZE),
            (float) (camZ - cameraChunkZ * (double) Chunk.SIZE), 0f, 0f);
        shader.use();

        // Visibility is independent of mesh scheduling. A stationary camera
        // reuses the exact previous visible lists and depth order. Otherwise
        // test coarse 8x8 chunk region bounds before testing individual meshes.
        long tP1a = System.nanoTime();
        if (visibleRevision != meshRevision || visibleRadius != renderRadius
                || visibleX != camX || visibleY != camY || visibleZ != camZ
                || !visibleProjectionView.equals(tmpProjView)) {
            visibleOpaque.clear();
            visibleCutout.clear();
            visibleTrans.clear();
            scanVisible(cameraChunkX, cameraChunkZ, renderRadius, camX, camY, camZ, frustum);
            visibleOpaque.sort((a, b) -> Float.compare(a.sortDistSq, b.sortDistSq));
            visibleCutout.sort((a, b) -> Float.compare(a.sortDistSq, b.sortDistSq));
            visibleTrans.sort((a, b) -> Float.compare(b.sortDistSq, a.sortDistSq));
            long planRevision = ++drawPlanRevision;
            opaquePlan.rebuild(visibleOpaque, 0, planRevision);
            cutoutPlan.rebuild(visibleCutout, 1, planRevision);
            transPlan.rebuild(visibleTrans, 2, planRevision);
            visibleX = camX; visibleY = camY; visibleZ = camZ;
            visibleRadius = renderRadius;
            visibleRevision = meshRevision;
            visibleProjectionView.set(tmpProjView);
            visibleTested = RenderStats.chunksTested;
            visibleDrawn = RenderStats.chunksDrawn;
            RenderStats.visibilityRebuilt = true;
        } else {
            RenderStats.chunksTested = visibleTested;
            RenderStats.chunksDrawn = visibleDrawn;
        }
        long tP1b = System.nanoTime();
        RenderStats.scanPass1Ms = (tP1b - tP1a) / 1_000_000f;
        buildsThisFrame = scheduleBuilds(cameraChunkX, cameraChunkZ, renderRadius, tP1b);
        RenderStats.scanBuildMs = (System.nanoTime() - tP1b) / 1_000_000f;
        RenderStats.ms[RenderStats.SCAN] = (System.nanoTime() - tDrain1) / 1_000_000f;
        long tDraw0 = System.nanoTime();
        drawOpaquePass();
        RenderStats.ms[RenderStats.DRAW] = (System.nanoTime() - tDraw0) / 1_000_000f;
        RenderStats.genBuilt = buildsThisFrame;
        if (RenderStats.detailedProfiling()) staleMeshWatchdog();

        // Sky has z=w and no depth writes, so drawing it after opaque depth
        // lets the GPU reject all terrain-covered pixels before expensive sky
        // shading. It must still precede all blended world passes.
        long skyStart = System.nanoTime();
        drawSkybox();
        RenderStats.ms[RenderStats.SKY] += (System.nanoTime() - skyStart) / 1_000_000f;


        if (camera.isThirdPerson()) {
            org.joml.Vector3d wp = camera.getPosition();
            net.openvoxel.engine.entity.PlayerEntity lp = net.openvoxel.engine.VoxelEngine.getEngine().getLocalPlayer();
            float playerScale = lp != null ? (float) lp.scale : 1f;
            playerRenderer.render(REL_PLAYER_POS, wp.x, wp.y, wp.z,
                    playerBodyYaw, playerHeadYaw, camera.getPitch(),
                    walkPhase, walkAmount, localPose, playerScale, projection, view);
        }
        if (extraRenderHook != null) extraRenderHook.accept(projection, view);

    long tTrans0 = System.nanoTime();
        drawTranslucentPass();
    RenderStats.ms[RenderStats.TRANS] = (System.nanoTime() - tTrans0) / 1_000_000f;
        long tClouds0 = System.nanoTime();

        drawClouds(projection, view, effDay, overcast);
        RenderStats.ms[RenderStats.CLOUDS] = (System.nanoTime() - tClouds0) / 1_000_000f;
        long tPart0 = System.nanoTime();

        net.openvoxel.engine.particles.ParticleEngine.render(camera, projection, view);
        RenderStats.ms[RenderStats.PARTICLES] = (System.nanoTime() - tPart0) / 1_000_000f;
        long tMisc0 = System.nanoTime();

        if (evictX != cameraChunkX || evictZ != cameraChunkZ || evictRadius != renderRadius) {
            removeMesh(cameraChunkX, cameraChunkZ, renderRadius + 2);
            evictX = cameraChunkX; evictZ = cameraChunkZ; evictRadius = renderRadius;
        }
        net.openvoxel.engine.world.block.Block liquid = cameraLiquid();
        if (liquid != null) {
            net.openvoxel.engine.world.block.LiquidProperties props =
                net.openvoxel.engine.world.block.LiquidProperties.of(liquid.getId());
            float strength = props.tintStrength * underwaterDepthFactor();
            drawUnderwaterOverlay(strength, props.tintR, props.tintG, props.tintB);
        }

        if (input != null) {
            var h = input.getHoverHit();
            if (h != null && !h.entity) drawHoverOutline(h);
        }
        if (showChunkBorders) drawChunkBorders();
        if (!camera.isThirdPerson() && !net.openvoxel.engine.ui.UIManager.get().hasActiveGUIs()) {
            drawCrosshair();
        }
        RenderStats.ms[RenderStats.MISC] = (System.nanoTime() - tMisc0) / 1_000_000f;
        RenderStats.endFrame();
    }

    private final int[] crosshairSizeW = new int[1];
    private final int[] crosshairSizeH = new int[1];
    private int crosshairW = -1, crosshairH = -1;
    private int crosshairViewportRev = -1;

    private void drawCrosshair() {
        if (crosshairW < 0 || crosshairViewportRev != camera.getViewportRevision()) {
            long window = net.openvoxel.engine.ui.UIManager.get().getWindow();
            org.lwjgl.glfw.GLFW.glfwGetWindowSize(window, crosshairSizeW, crosshairSizeH);
            crosshairW = crosshairSizeW[0];
            crosshairH = crosshairSizeH[0];
            crosshairViewportRev = camera.getViewportRevision();
        }
        float cx = crosshairW * 0.5f, cy = crosshairH * 0.5f;
        final float arm = 5f, thick = 1.5f;

        net.openvoxel.engine.ui.GLUIRenderer.setup2DRendering(crosshairW, crosshairH);
        net.openvoxel.engine.ui.GLUIRenderer.drawRect(cx - thick, cy - arm, thick * 2, arm * 2, 1f, 1f, 1f, 0.75f);
        net.openvoxel.engine.ui.GLUIRenderer.drawRect(cx - arm, cy - thick, arm * 2, thick * 2, 1f, 1f, 1f, 0.75f);
        net.openvoxel.engine.ui.GLUIRenderer.restore3DRendering();
    }

    private void drawTranslucentPass() {
        net.openvoxel.engine.gfx.Gfx.get().setBlend(true);
        net.openvoxel.engine.gfx.Gfx.get().setPolygonOffset(-1f, true);
        net.openvoxel.engine.gfx.Gfx.get().setCullFace(true);
        // Back-to-front: translucent surfaces must blend far-to-near.
        cutoutShader.use();
        long t0 = System.nanoTime();
        transPlan.draw(2, cutoutShader);
        net.openvoxel.engine.gfx.Gfx.get().setPolygonOffset(-1f, false);
        net.openvoxel.engine.gfx.Gfx.get().setCullFace(false);
        net.openvoxel.engine.gfx.Gfx.get().setBlend(false);
        net.openvoxel.engine.gfx.Gfx.get().useProgram(null);
        RenderStats.transDrawMs = (System.nanoTime() - t0) / 1_000_000f;
    }

    private void drawOpaquePass() {
        // Chunk geometry is wound CCW-outward; culling the back faces halves
        // the rasterised fragments (and the cutout pass has no early-z).
        net.openvoxel.engine.gfx.Gfx.get().setCullFace(true);
        // Front-to-back: nearest chunk first so early-z rejects the fragments
        // of everything hidden behind it. The list is in grid order otherwise.
        // The main opaque shader has no discard, so the GPU can run early-z.
        opaquePlan.draw(0, shader);
        // Cutout (alpha-tested) foliage: own shader with discard, own pass.
        if (!visibleCutout.isEmpty()) {
            // Leaves emit only ONE face per shared leaf-to-leaf plane (faces
            // 0/3/5), relying on that single quad being visible from both
            // sides. Culling would hide it from the opposite side.
            net.openvoxel.engine.gfx.Gfx.get().setCullFace(false);
            cutoutShader.use();
            cutoutPlan.draw(1, cutoutShader);
            shader.use();
            net.openvoxel.engine.gfx.Gfx.get().setCullFace(true);
        }
        net.openvoxel.engine.gfx.Gfx.get().setCullFace(false);
    }

    private void scanVisible(int cx, int cz, int radius, double camX, double camY,
                             double camZ, FrustumIntersection frustum) {
        int minX = cx - radius, maxX = cx + radius;
        int minZ = cz - radius, maxZ = cz + radius;
        float relY = (float) -(camY + Camera.EYE_OFFSET);
        for (int rx = minX >> REGION_SHIFT; rx <= maxX >> REGION_SHIFT; rx++) {
            int x0 = Math.max(minX, rx << REGION_SHIFT);
            int x1 = Math.min(maxX, (rx << REGION_SHIFT) + REGION_SIZE - 1);
            float a = (float)(x0 * (double)Chunk.SIZE - camX);
            float b = (float)((x1 + 1.0) * Chunk.SIZE - camX);
            for (int rz = minZ >> REGION_SHIFT; rz <= maxZ >> REGION_SHIFT; rz++) {
                int ri = regionIndex(rx, rz);
                if (!regionPresent[ri]) continue;
                int z0 = Math.max(minZ, rz << REGION_SHIFT);
                int z1 = Math.min(maxZ, (rz << REGION_SHIFT) + REGION_SIZE - 1);
                float c = (float)(z0 * (double)Chunk.SIZE - camZ);
                float d = (float)((z1 + 1.0) * Chunk.SIZE - camZ);
                RenderStats.regionsTested++;
                // Small epsilon makes the two-level test conservative at
                // floating-point frustum boundaries.
                if (!frustum.testAab(a - 0.02f, relY + regionMinY[ri] - 0.02f,
                        c - 0.02f, b + 0.02f, relY + regionMaxY[ri] + 0.02f, d + 0.02f)) continue;
                RenderStats.regionsDrawn++;
                for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) {
                    int gi = gridIndex(x, z);
                    ChunkMesh m = meshGrid[gi];
                    if (m == null || meshGridKey[gi] != pack(x, z) || !m.hasGeometry()) continue;
                    collectIfVisible(m, x, z, camX, camY, camZ, frustum, gridMinY[gi], gridMaxY[gi]);
                }
            }
        }
    }

    // Prepare nearest-first offsets once per distance. A bounded cursor
    // replaces the old world lookup + full candidate sort on every frame.
    static int[] distanceOffsets(int radius) {
        int w = radius * 2 + 1;
        long[] sort = new long[w * w];
        int i = 0;
        for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
            int encoded = ((dx & 0xffff) << 16) | (dz & 0xffff);
            sort[i++] = ((long)(dx * dx + dz * dz) << 32) | (encoded & 0xffffffffL);
        }
        Arrays.sort(sort);
        int[] result = new int[sort.length];
        for (i = 0; i < sort.length; i++) result[i] = (int)sort[i];
        return result;
    }

    private int scheduleBuilds(int cx, int cz, int radius, long now) {
        if (buildRadius != radius || buildCamX != cx || buildCamZ != cz) {
            if (buildRadius != radius) buildOffsets = distanceOffsets(radius);
            buildRadius = radius;
            buildCamX = cx; buildCamZ = cz;
            buildCursor = 0;
            nextBuildSearchNs = 0;
        }
        if (genMeshPermits.availablePermits() <= 0 || now < nextBuildSearchNs) return 0;
        int builds = 0, probes = 0;
        while (buildCursor < buildOffsets.length && probes < 512 && builds < MAX_BUILDS_PER_FRAME
                && genMeshPermits.availablePermits() > 0) {
            int offset = buildOffsets[buildCursor++];
            int x = cx + (short)(offset >>> 16), z = cz + (short)offset;
            long key = pack(x, z);
            probes++;
            if (gridGet(x, z, key) != null || meshStates.contains(key)) continue;
            Chunk chunk = world.getChunkIfLoaded(x, z);
            if (chunk == null || !chunk.isFilled() || !neighborsReady(x, z) || !meshStates.add(key)) continue;
            RenderStats.scanCandidates++;
            if (submitMeshBuild(x, z, chunk, false)) builds++;
            else meshStates.remove(key);
        }
        RenderStats.buildProbes = probes;
        if (buildCursor == buildOffsets.length) {
            buildCursor = 0;
            nextBuildSearchNs = now + 50_000_000L;
        } else if (builds == 0) nextBuildSearchNs = now + 1_000_000L;
        return builds;
    }

    /** Frustum-tests one chunk and, if visible, queues it for the draw passes. */
    private void collectIfVisible(ChunkMesh mesh, int cx, int cz,
                                  double camX, double camY, double camZ,
                                  org.joml.FrustumIntersection frustum,
                                  float minY, float maxY) {
        RenderStats.chunksTested++;

        float relX = (float) (cx * (double) Chunk.SIZE - camX);
        float relY = (float) -(camY + Camera.EYE_OFFSET); // origin = eye
        float relZ = (float) (cz * (double) Chunk.SIZE - camZ);

        float yLo = relY + minY;
        float yHi = relY + maxY;
        if (!frustum.testAab(relX, yLo, relZ,
                relX + Chunk.SIZE, yHi, relZ + Chunk.SIZE)) {
            return;
        }
        RenderStats.chunksDrawn++;
        mesh.sortDistSq = relX * relX + relZ * relZ;
        if (!mesh.opaqueBatches().isEmpty()) visibleOpaque.add(mesh);
        if (mesh.hasCutout()) visibleCutout.add(mesh);
        if (mesh.hasTranslucent()) visibleTrans.add(mesh);
    }

    public void invalidateChunk(int cx, int cz, boolean priority) {
        if (closing) return;
        long key = pack(cx, cz);
        if (!meshStates.add(key)) {

            (priority ? dirtyAgainEdit : dirtyAgainGen).add(key);
            return;
        }
        Chunk chunk = world.getChunkIfLoaded(cx, cz);
        if (chunk == null) {
            meshStates.remove(key);
            return;
        }

        if (!neighborsReady(cx, cz)) {
            meshStates.remove(key);
            if (deferredInvalidationSet.add(key)) deferredInvalidations.add(key);
            return;
        }
        if (!submitMeshBuild(cx, cz, chunk, priority)) {
            meshStates.remove(key);
            if (deferredInvalidationSet.add(key)) deferredInvalidations.add(key);
        }
    }

    private void consumeDirtyAgain(long key, int cx, int cz) {
        try {
            if (dirtyAgainEdit.remove(key)) {
                invalidateChunk(cx, cz, true);
            } else if (dirtyAgainGen.remove(key)) {
                invalidateChunk(cx, cz, false);
            }
        } catch (Throwable ignored) {
        }
    }

    private final Object publishLock = new Object();
    private boolean submitMeshBuild(int cx, int cz, Chunk chunk, boolean priority) {
        if (closing || (!priority && !genMeshPermits.tryAcquire())) return false;
        long epoch = meshEpoch;
        try {
            (priority ? editPool : mesherPool).submit(() -> {
                try {
                    ChunkMesher.Result result = mesher.mesh(cx, cz, chunk);
                    PendingMesh pending = new PendingMesh(pack(cx, cz), cx, cz, result, !priority, chunk, epoch);
                    synchronized (publishLock) {
                        if (closing || epoch != meshEpoch) discardPending(pending);
                        else (priority ? pendingEditUpdates : pendingUpdates).add(pending);
                    }
                } catch (Throwable t) {
                    synchronized (publishLock) {
                        if (!priority) genMeshPermits.release();
                        if (epoch == meshEpoch && !closing) {
                            long key = pack(cx, cz);
                            meshStates.remove(key);
                            if (deferredInvalidationSet.add(key)) deferredInvalidations.add(key);
                        }
                    }
                    System.err.println("[renderer] mesh failed for " + cx + "," + cz + ":");
                    t.printStackTrace();
                }
            });
            return true;
        } catch (java.util.concurrent.RejectedExecutionException ex) {
            if (!priority) genMeshPermits.release();
            return false;
        }
    }

    private void discardPending(PendingMesh pm) {
        ChunkMesher.releaseMeshArrays(pm.result);
        if (pm.genPermit) genMeshPermits.release();
    }

    public void invalidateChunk(int cx, int cz) {
        invalidateChunk(cx, cz, false);
    }

    public void invalidateBlock(int x, int y, int z) {
        int chunkX = Math.floorDiv(x, Chunk.SIZE);
        int chunkZ = Math.floorDiv(z, Chunk.SIZE);

        invalidateChunk(chunkX, chunkZ, true);

        int lx = Math.floorMod(x, Chunk.SIZE);
        int lz = Math.floorMod(z, Chunk.SIZE);

        boolean north = (lz == 0);
        boolean east  = (lx == Chunk.SIZE - 1);
        boolean south = (lz == Chunk.SIZE - 1);
        boolean west  = (lx == 0);

        if (west)  invalidateChunk(chunkX - 1, chunkZ, true);
        if (east)  invalidateChunk(chunkX + 1, chunkZ, true);
        if (north) invalidateChunk(chunkX,     chunkZ - 1, true);
        if (south) invalidateChunk(chunkX,     chunkZ + 1, true);

        if (west  && north) invalidateChunk(chunkX - 1, chunkZ - 1, true);
        if (west  && south) invalidateChunk(chunkX - 1, chunkZ + 1, true);
        if (east  && north) invalidateChunk(chunkX + 1, chunkZ - 1, true);
        if (east  && south) invalidateChunk(chunkX + 1, chunkZ + 1, true);
    }

    public void clearAllMeshes() {
        synchronized (publishLock) {
            meshEpoch++;
            PendingMesh pm;
            while ((pm = pendingUpdates.poll()) != null) discardPending(pm);
            while ((pm = pendingEditUpdates.poll()) != null) discardPending(pm);
            meshStates.clear();
            dirtyAgainGen.clear();
            dirtyAgainEdit.clear();
            deferredInvalidations.clear();
            deferredInvalidationSet.clear();
        }
        meshCache.removeIf((key, m) -> { m.delete(); return true; });
        Arrays.fill(meshGrid, null);
        Arrays.fill(meshGridKey, GRID_EMPTY_KEY);
        Arrays.fill(regionPresent, false);
        uploadedLightVersions.clear();
        meshRevision++;
        buildCursor = 0;
        nextBuildSearchNs = 0;
        visibleOpaque.clear();
        visibleCutout.clear();
        visibleTrans.clear();
        opaquePlan.dispose(); cutoutPlan.dispose(); transPlan.dispose();
    }

    public void cleanup() {
        closing = true;
        outline.dispose();
        WorldQuads.dispose();
        playerRenderer.dispose();
        net.openvoxel.engine.ui.GLUIRenderer.cleanup();

        if (skyShader != null) skyShader.delete();
        if (skyMesh != null) net.openvoxel.engine.gfx.Gfx.get().deleteMesh(skyMesh);
        if (cloudShader != null) cloudShader.delete();
        if (cloudMesh != null) net.openvoxel.engine.gfx.Gfx.get().deleteMesh(cloudMesh);

        if (overlayShader != null) overlayShader.delete();
        if (overlayMesh != null) net.openvoxel.engine.gfx.Gfx.get().deleteMesh(overlayMesh);

        shader.delete();
        if (cutoutShader != null) cutoutShader.delete();

        for (Block block : BlockRegistry.all()) {
            block.forEachTexture(Texture::cleanup);
        }

        clearAllMeshes();
        ChunkMesh.disposeStaging();
        MemoryUtil.memFree(matBuffer);
        mesherPool.shutdownNow();
        editPool.shutdownNow();
    }

    private void drawSkybox() {
        Matrix4f proj = camera.getProjectionMatrix();
        Matrix4f view = camera.getViewMatrix();

        net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
        gfx.setDepthTest(true);
        gfx.setDepthMask(false);
        gfx.setDepthFuncLessOrEqual(true);

        skyShader.use();

        matBuffer.clear(); proj.get(matBuffer);
        skyShader.uniformMatrix4("projection", matBuffer);

        matBuffer.clear(); view.get(matBuffer);
        skyShader.uniformMatrix4("view", matBuffer);

        skyShader.uniform1f("uTime", SkyState.timeOfDay01());
        skyShader.uniform1f("uClouds", SkyState.cloudCover());

        double ang = 2.0 * Math.PI * SkyState.timeOfDay01();
        float sy = (float) Math.sin(ang);
        float sz = (float) Math.cos(ang);

        skyShader.uniform3f("uSunDir",  0f, sy, sz);
        skyShader.uniform3f("uMoonDir", 0f, -sy, -sz);

        skyShader.uniform1f("uStars", 5.0f);

        gfx.drawMesh(skyMesh, false);

        gfx.useProgram(null);

        gfx.setDepthFuncLessOrEqual(false);
        gfx.setDepthMask(true);
    }

    private static float cloudCellHash(int x, int z) {
        float s = (float) Math.sin(x * 127.1 + z * 311.7) * 43758.5453f;
        return s - (float) Math.floor(s);
    }

    private void rebuildCloudMesh(int bucket, int ax, int az, double drift) {
        cloudCoverBucket = bucket;
        cloudAnchorX = ax;
        cloudAnchorZ = az;
        cloudDrift = drift;
        float cover = bucket / 16f;
        net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
        if (cloudMesh == null) cloudMesh = gfx.createMesh(new int[]{3, 4}, false);
        float[] out = cloudVerts;
        int n = 0;
        for (int i = -CLOUD_RADIUS; i <= CLOUD_RADIUS; i++) {
            for (int j = -CLOUD_RADIUS; j <= CLOUD_RADIUS; j++) {
                if (cloudCellHash(ax + i, az + j) >= cover) continue;
                float a = 0.55f + 0.30f * cloudCellHash(ax + i + 9173, az + j - 7211);
                float x0 = i * CLOUD_CELL + 1f, z0 = j * CLOUD_CELL + 1f;
                float x1 = (i + 1) * CLOUD_CELL - 1f, z1 = (j + 1) * CLOUD_CELL - 1f;
                out[n++] = x0; out[n++] = 0f; out[n++] = z0; out[n++] = 1f; out[n++] = 1f; out[n++] = 1f; out[n++] = a;
                out[n++] = x1; out[n++] = 0f; out[n++] = z0; out[n++] = 1f; out[n++] = 1f; out[n++] = 1f; out[n++] = a;
                out[n++] = x1; out[n++] = 0f; out[n++] = z1; out[n++] = 1f; out[n++] = 1f; out[n++] = 1f; out[n++] = a;
                out[n++] = x0; out[n++] = 0f; out[n++] = z0; out[n++] = 1f; out[n++] = 1f; out[n++] = 1f; out[n++] = a;
                out[n++] = x1; out[n++] = 0f; out[n++] = z1; out[n++] = 1f; out[n++] = 1f; out[n++] = 1f; out[n++] = a;
                out[n++] = x0; out[n++] = 0f; out[n++] = z1; out[n++] = 1f; out[n++] = 1f; out[n++] = 1f; out[n++] = a;
            }
        }
        cloudVertexCount = n;
        if (cloudUploadBuf == null) {
            cloudUploadBuf = org.lwjgl.BufferUtils.createFloatBuffer(CLOUD_MAX_FLOATS);
        }
        java.nio.FloatBuffer fb = cloudUploadBuf;
        fb.clear();
        fb.put(out, 0, n).flip();
        gfx.uploadMeshData(cloudMesh, fb, n);
    }

    /** Cloud layer: drifting quads at CLOUD_Y, coverage from SkyState. */
    private void drawClouds(Matrix4f projection, Matrix4f view, float effDay, float overcast) {
        float cover = SkyState.cloudCover();
        if (cover <= 0.01f) return;
        double drift = SkyState.ticks() / 20.0 * CLOUD_WIND;
        int ax = (int) Math.floor((camera.getPosition().x - drift) / CLOUD_CELL);
        int az = (int) Math.floor(camera.getPosition().z / CLOUD_CELL);
        int bucket = Math.round(cover * 16f);
        if (bucket != cloudCoverBucket || ax != cloudAnchorX || az != cloudAnchorZ) {
            rebuildCloudMesh(bucket, ax, az, drift);
        }
        if (cloudVertexCount == 0) return;
        net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
        gfx.setDepthTest(true);
        gfx.setDepthMask(false);
        gfx.setBlend(true);
        cloudShader.use();
        matBuffer.clear(); projection.get(matBuffer);
        cloudShader.uniformMatrix4("projection", matBuffer);
        matBuffer.clear(); view.get(matBuffer);
        cloudShader.uniformMatrix4("view", matBuffer);
        matBuffer.clear(); tmpModel.identity()
                .translate((float) (cloudAnchorX * CLOUD_CELL + cloudDrift), CLOUD_Y,
                           (float) (cloudAnchorZ * CLOUD_CELL))
                .get(matBuffer);
        cloudShader.uniformMatrix4("model", matBuffer);
        org.joml.Vector3d cp = camera.getPosition();
        cloudShader.uniform3f("uCamPos", (float) cp.x, (float) cp.y, (float) cp.z);
        cloudShader.uniform1f("uFogStart", camera.getRenderDistance() * 16f * 1.5f);
        float r = 0.30f + 0.70f * effDay, g = 0.33f + 0.67f * effDay, b = 0.42f + 0.58f * effDay;
        float gray = 0.75f - 0.20f * overcast;
        cloudShader.uniform3f("uTint", r * gray, g * gray, b * gray);
        gfx.drawMesh(cloudMesh, false);
        gfx.useProgram(null);
        gfx.setDepthMask(true);
        gfx.setBlend(false);
    }

    private void drawHoverOutline(InputHandler.Hit h) {
        long state = world.getState(h.x, h.y, h.z);
        Block type = BlockRegistry.byId(BlockState.typeId(state));
        if (type == BlockRegistry.AIR) return;
        java.util.List<net.openvoxel.engine.physics.AABB> boxes =
            type.collisionBoxes(Block.around(world, h.x, h.y, h.z), state);
        if (boxes.isEmpty()) return;

        final float EPS = 0.002f;
        int need = boxes.size() * 24 * 3;
        if (hoverVerts == null || hoverVerts.length < need) {
            hoverVerts = new float[Math.max(need, 512)];
        }
        float[] verts = hoverVerts;
        int i = 0;
        org.joml.Vector3d cam = camera.getPosition();
        double crx = cam.x, cry = cam.y + Camera.EYE_OFFSET, crz = cam.z;
        for (net.openvoxel.engine.physics.AABB b : boxes) {
            float x0 = (float) (h.x + b.minX - EPS - crx), y0 = (float) (h.y + b.minY - EPS - cry), z0 = (float) (h.z + b.minZ - EPS - crz);
            float x1 = (float) (h.x + b.maxX + EPS - crx), y1 = (float) (h.y + b.maxY + EPS - cry), z1 = (float) (h.z + b.maxZ + EPS - crz);
            i = edge(verts, i, x0,y0,z0, x1,y0,z0); i = edge(verts, i, x1,y0,z0, x1,y0,z1);
            i = edge(verts, i, x1,y0,z1, x0,y0,z1); i = edge(verts, i, x0,y0,z1, x0,y0,z0);
            i = edge(verts, i, x0,y1,z0, x1,y1,z0); i = edge(verts, i, x1,y1,z0, x1,y1,z1);
            i = edge(verts, i, x1,y1,z1, x0,y1,z1); i = edge(verts, i, x0,y1,z1, x0,y1,z0);
            i = edge(verts, i, x0,y0,z0, x0,y1,z0); i = edge(verts, i, x1,y0,z0, x1,y1,z0);
            i = edge(verts, i, x1,y0,z1, x1,y1,z1); i = edge(verts, i, x0,y0,z1, x0,y1,z1);
        }
        outline.draw(verts, i / 3, camera.getProjectionMatrix(), camera.getViewMatrix());
    }

    private static int edge(float[] v, int i, float ax, float ay, float az, float bx, float by, float bz) {
        v[i++] = ax; v[i++] = ay; v[i++] = az;
        v[i++] = bx; v[i++] = by; v[i++] = bz;
        return i;
    }

    private void drawChunkBorders() {
        int ccx = (int) Math.floor(camera.getPosition().x) >> 4;
        int ccz = (int) Math.floor(camera.getPosition().z) >> 4;
        int r = camera.getRenderDistance();
        int pillarsPerChunk = 4 * Chunk.SIZE;
        int vertsPerChunk = pillarsPerChunk * 6 + 2 * 4 * 6;
        int need = (2 * r + 1) * (2 * r + 1) * vertsPerChunk;
        if (borderVerts == null || borderVerts.length < need) {
            borderVerts = new float[need];
        }
        float[] v = borderVerts;
        int i = 0;
        org.joml.Vector3d cam = camera.getPosition();
        double crx = cam.x, cry = cam.y + Camera.EYE_OFFSET, crz = cam.z;
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                int cx = ccx + dx, cz = ccz + dz;
                float x0 = (float) (cx * 16.0 - crx), z0 = (float) (cz * 16.0 - crz);
                float x1 = x0 + 16f, z1 = z0 + 16f;
                float y0 = (float) -cry, y1 = (float) (Chunk.HEIGHT - cry);
                for (int k = 0; k < Chunk.SIZE; k++) {
                    i = edge(v, i, x0 + k, y0, z0, x0 + k, y1, z0); // west  (x varies)
                    i = edge(v, i, x1,     y0, z0 + k, x1, y1, z0 + k); // east
                    i = edge(v, i, x0 + k, y0, z1, x0 + k, y1, z1); // south
                    i = edge(v, i, x0,     y0, z0 + k, x0, y1, z0 + k); // north
                }
                // Horizontal rings at y=0 and y=HEIGHT.
                for (float yy : new float[]{y0, y1}) {
                    i = edge(v, i, x0, yy, z0, x1, yy, z0);
                    i = edge(v, i, x1, yy, z0, x1, yy, z1);
                    i = edge(v, i, x1, yy, z1, x0, yy, z1);
                    i = edge(v, i, x0, yy, z1, x0, yy, z0);
                }
            }
        }
        outline.draw(v, i / 3, camera.getProjectionMatrix(), camera.getViewMatrix());
    }

    public void forceRelight(int cx, int cz) {
        Chunk self = world.getChunkIfLoaded(cx, cz);
        if (self == null) return;
        self.clearLight();
        invalidateChunk(cx, cz, false);
        for (int[] d : NB) {
            Chunk nb = world.getChunkIfLoaded(cx + d[0], cz + d[1]);
            if (nb != null) {
                nb.clearLight();
                invalidateChunk(cx + d[0], cz + d[1], false);
            }
        }
    }

    public void debugDumpChunk(int cx, int cz) {
        long key = pack(cx, cz);
        ChunkMesh m = meshCache.get(key);
        Chunk c = world.getChunkIfLoaded(cx, cz);
        StringBuilder sb = new StringBuilder("[debug] chunk " + cx + "," + cz);
        sb.append(" meshBuilt=").append(m != null ? m.blockVersionAtBuild : -1);
        sb.append(" data=").append(c != null ? c.blockVersion() : -1);
        sb.append(" sky=").append(c != null ? c.skylightVersion() : -1);
        int[] rec = uploadedLightVersions.get(key);
        if (rec != null) {
            sb.append(" recSky=[").append(rec[0]).append(',').append(rec[1]).append(',')
                    .append(rec[2]).append(',').append(rec[3]).append(']');
            sb.append(" recBlk=[").append(rec[4]).append(',').append(rec[5]).append(',')
                    .append(rec[6]).append(',').append(rec[7]).append(']');
        } else {
            sb.append(" rec=none");
        }
        for (int i = 0; i < 4; i++) {
            Chunk nb = world.getChunkIfLoaded(cx + NB[i][0], cz + NB[i][1]);
            sb.append(" nb").append(i).append('=').append(nb != null ? nb.blockVersion() : -1);
        }
        System.err.println(sb.toString());
    }

    private long lastWatchdogNanos;
    private final java.util.HashMap<Long, Long> buildingStaleSince = new java.util.HashMap<>();
    private long lastStackDumpNanos;
    private void staleMeshWatchdog() {
        long now = System.nanoTime();
        if (now - lastWatchdogNanos < 2_000_000_000L) return;
        lastWatchdogNanos = now;
        final int LIMIT = 6;
        int found = 0;
        long[] keys = meshCache.keys();
        for (int i = 0; i < keys.length && found < LIMIT; i++) {
            long key = keys[i];
            ChunkMesh m = meshCache.get(key);
            if (m == null) continue;
            int cx = (int) (key >> 32), cz = (int) key;
            Chunk c = world.getChunkIfLoaded(cx, cz);
            if (c == null) continue;
            if (m.blockVersionAtBuild >= c.blockVersion()) continue;
            found++;
            String state;
            if (meshStates.contains(key)) state = "BUILDING";
            else if (dirtyAgainEdit.contains(key)) state = "PARKED-EDIT";
            else if (dirtyAgainGen.contains(key)) state = "PARKED-GEN";
            else if (deferredInvalidationSet.contains(key)) state = "DEFERRED";
            else state = "LOST";
            if (state.equals("BUILDING")) {
                Long since = buildingStaleSince.get(key);
                if (since == null) {
                    buildingStaleSince.put(key, now);
                } else if (now - since > 5_000_000_000L
                        && now - lastStackDumpNanos > 2_000_000_000L) {
                    lastStackDumpNanos = now;
                    System.err.println("[watchdog] chunk " + cx + "," + cz
                            + " stuck BUILDING for " + (now - since) / 1_000_000_000L
                            + "s; worker stacks:");
                    for (java.util.Map.Entry<Thread, StackTraceElement[]> e
                            : Thread.getAllStackTraces().entrySet()) {
                        String tn = e.getKey().getName();
                        if (!tn.startsWith("chunk-mesher-") && !tn.equals("chunk-edit-mesh")) continue;
                        StackTraceElement[] st = e.getValue();
                        System.err.println("  " + tn + " " + e.getKey().getState() + ":");
                        for (int f = 0; f < Math.min(st.length, 12); f++) {
                            System.err.println("    at " + st[f]);
                        }
                    }
                    buildingStaleSince.put(key, now);
                }
            } else {
                buildingStaleSince.remove(key);
            }
            System.err.println("[watchdog] stale chunk " + cx + "," + cz
                    + " meshBuilt=" + m.blockVersionAtBuild + " data=" + c.blockVersion()
                    + " state=" + state
                    + " qGen=" + pendingUpdates.size() + " qEdit=" + pendingEditUpdates.size()
                    + " deferred=" + deferredInvalidations.size());
        }
    }

    private boolean neighborsReady(int cx, int cz) {
        for (int i = 0; i < 4; i++) {
            int nx = cx + NB[i][0], nz = cz + NB[i][1];
            if (Math.abs(nx - camChunkX) > renderRadiusCached
                    || Math.abs(nz - camChunkZ) > renderRadiusCached) continue; // rim
            if (world.getChunkIfLoaded(nx, nz) == null) return false;
        }
        return true;
    }

    private void removeMesh(int centerCx, int centerCz, int radius) {
        meshCache.removeIf((key, mesh) -> {
            int cx = (int) (key >> 32);
            int cz = (int) (key & 0xFFFFFFFFL);
            boolean far = Math.abs(cx - centerCx) > radius || Math.abs(cz - centerCz) > radius;
            if (far) {
                mesh.delete();
            gridRemove(key);
                uploadedLightVersions.remove(key);
            }
            return far;
        });
    }

    private boolean isCameraInLiquid() {
        return cameraLiquid() != null;
    }

    private net.openvoxel.engine.world.block.Block cameraLiquid() {
        int gx = (int)Math.floor(camera.getPosition().x);
        int gy = (int)Math.floor(camera.getPosition().y + 1);
        int gz = (int)Math.floor(camera.getPosition().z);
        AbstractBlock b = world.getBlock(gx, gy, gz);
        return (b != null && b.getBlock().isLiquid()) ? b.getBlock() : null;
    }

    private float underwaterDepthFactor() {
        int gx = (int)Math.floor(camera.getPosition().x);
        int gy = (int)Math.floor(camera.getPosition().y);
        int gz = (int)Math.floor(camera.getPosition().z);

        int search = 6;
        int y = gy;
        while (y < gy + search) {
            AbstractBlock b = world.getBlock(gx, y, gz);
            if (b == null || !b.getBlock().isLiquid()) break;
            y++;
        }
        int topNonWaterY = y;
        float depth = (topNonWaterY - gy);
        return Math.max(0f, Math.min(1f, depth / 3f));
    }

    private void drawUnderwaterOverlay(float strength, float r, float g, float b) {
        if (strength <= 0f) return;

        net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
        gfx.setDepthTest(false);
        gfx.setBlend(true);

        overlayShader.use();
        overlayShader.uniform3f("uColor", r, g, b);
        overlayShader.uniform1f("uStrength", Math.min(strength, 0.8f));

        gfx.drawMesh(overlayMesh, false);
        gfx.useProgram(null);

        gfx.setBlend(false);
        gfx.setDepthTest(true);
    }

    private static long pack(int cx, int cz) { return net.openvoxel.engine.world.ChunkKey.key(cx, cz); }

    public float getDayFactor() { return currentDayFactor; }
}
