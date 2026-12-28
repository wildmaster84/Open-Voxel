package net.openvoxel.engine.rendering;

import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.input.InputHandler;
import net.openvoxel.engine.rendering.FaceRenderer.FaceDirection;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.AbstractBlock;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

import org.joml.Matrix4f;
import org.joml.FrustumIntersection;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public class Renderer {
    private final World world;
    private final Camera camera;

    private ShaderProgram shader;
    private ShaderProgram skyShader;
    private ShaderProgram overlayShader;

    private net.openvoxel.engine.gfx.GfxMesh skyMesh;
    private net.openvoxel.engine.gfx.GfxMesh overlayMesh;


    private final FloatBuffer matBuffer = MemoryUtil.memAllocFloat(16);
    private final Matrix4f tmpModel = new Matrix4f();

    private static final class TransItem { ChunkMesh mesh; float relX, relY, relZ; }
    private final java.util.ArrayList<TransItem> transQueue = new java.util.ArrayList<>(64);
    private int transQueueLen;
    private final Matrix4f tmpProjView = new Matrix4f();
    private static final org.joml.Vector3f REL_PLAYER_POS =
            new org.joml.Vector3f(0f, (float) -Camera.EYE_OFFSET, 0f);
    private final FrustumIntersection tmpFrustum = new FrustumIntersection();
    private static final int[][] NB = {{0,-1},{0,1},{-1,0},{1,0}};
    private static final int[] OPP = {1, 0, 3, 2};
    private static final BlockType[] VALUES = BlockType.values();
    private final java.util.Set<Texture> seenAnimatedTextures =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    private final LongObjectHashMap<ChunkMesh> meshCache = new LongObjectHashMap<>(2048);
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
            Math.max(1, Runtime.getRuntime().availableProcessors() / 2), r -> {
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
    private long lastSlowLogNanos;
    private long lastGcCountSeen;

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
        PendingMesh(long key, int cx, int cz, ChunkMesher.Result result, boolean genPermit) {
            this.key = key;
            this.cx = cx;
            this.cz = cz;
            this.result = result;
            this.genPermit = genPermit;
        }
    }

    public Renderer(World world, Camera camera) {
        this.world = world;
        this.camera = camera;
        this.mesher = new ChunkMesher(world, VoxelEngine.getLightEngine());
        net.openvoxel.engine.world.block.BlockType.reloadTextures();

        setupGL();
        setupShaders();
        cacheUniforms();
        setupSkybox();
        setupUnderwaterOverlay();
        outline.init();
        if (net.openvoxel.engine.gfx.Gfx.get() instanceof net.openvoxel.engine.gfx.OpenGLGfx) {
            ((net.openvoxel.engine.gfx.OpenGLGfx) net.openvoxel.engine.gfx.Gfx.get())
                    .warmMeshPool(ChunkMesh.PACKED, 1536);
        }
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
        cloudShader = new ShaderProgram(ShaderSources.CLOUD_VERT, ShaderSources.CLOUD_FRAG);
    }

    private void cacheUniforms() {
        shader.use();
        shader.uniform1i("blockTexture", 0);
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
                if (under != null && under.getType() != null
                        && under.getType() != BlockType.AIR) {
                    net.openvoxel.engine.audio.SoundEngine.play(
                            "block." + under.getType().soundGroup() + ".step",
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
        for (BlockType type : VALUES) {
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

        drawSkybox();
        shader.use();

        Matrix4f projection = camera.getProjectionMatrix();
        Matrix4f view = camera.getViewMatrix();

        matBuffer.clear(); projection.get(matBuffer);
        shader.uniformMatrix4("projection", matBuffer);

        matBuffer.clear(); view.get(matBuffer);
        shader.uniformMatrix4("view", matBuffer);

        FrustumIntersection frustum = tmpFrustum;
        frustum.set(projection.mul(view, tmpProjView));

        float day = dayAmount(SkyState.timeOfDay01());
        float overcast = SkyState.cloudCover();
        float effDay = day * (1f - 0.35f * overcast);
        currentDayFactor = effDay;
        shader.uniform1f("uDayFactor", effDay);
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
            ChunkMesh mesh = null;
            boolean arraysReleased = false, permitReleased = false;
            try {

            long tUp0 = System.nanoTime();
            net.openvoxel.engine.gfx.OpenGLGfx.uploadDeferred = false;

            ChunkMesh oldMesh = meshCache.remove(pm.key);
            long tDel0 = System.nanoTime();
            if (oldMesh != null) oldMesh.delete();
            float delMs = (System.nanoTime() - tDel0) / 1_000_000f;
            if (delMs > RenderStats.drainDelMaxMs) RenderStats.drainDelMaxMs = delMs;
            long cpu0 = RenderStats.threadCpuNow();
            float addWholePre = RenderStats.drainAddWholeMs;

            float createPre = RenderStats.drainCreateMs;
            float copyPre = RenderStats.drainCopyMs;
            float upWholePre = RenderStats.drainUploadWholeMs;
            float allocPre = RenderStats.drainAllocMs;
            float attribPre = RenderStats.drainAttribMs;
            float subPre = RenderStats.drainSubMs;
            long tCtor0 = System.nanoTime();
            mesh = new ChunkMesh();
            float ctorMs = (System.nanoTime() - tCtor0) / 1_000_000f;
            RenderStats.drainCtorMs += ctorMs;
            if (ctorMs > RenderStats.drainCtorMaxMs) RenderStats.drainCtorMaxMs = ctorMs;
        for (ChunkMesher.Piece p : pm.result.opaque) {
            mesh.addOpaque(p.texture, p.verts);
        }
        for (ChunkMesher.Piece p : pm.result.translucent) {
            mesh.addTranslucent(p.texture, p.verts);
        }
            long tAddsEnd = System.nanoTime();

            float midMs = (tAddsEnd - tDel0) / 1_000_000f - delMs;
            RenderStats.drainMidMs += midMs;
            if (midMs > RenderStats.drainMidMaxMs) RenderStats.drainMidMaxMs = midMs;

            float iterResid = midMs - ctorMs - (RenderStats.drainAddWholeMs - addWholePre);
            if (iterResid > RenderStats.drainIterResidMaxMs) RenderStats.drainIterResidMaxMs = iterResid;

            float midCpuMs = (RenderStats.threadCpuNow() - cpu0) / 1_000_000f;
            RenderStats.drainMidCpuMs += midCpuMs;
            if (midCpuMs > RenderStats.drainMidCpuMaxMs) RenderStats.drainMidCpuMaxMs = midCpuMs;
            if (net.openvoxel.engine.gfx.OpenGLGfx.uploadDeferred) {

                mesh.delete();
                pendingUpdates.add(pm);
                break;
            }
            mesh.setBounds(pm.result.minY, pm.result.maxY);

            ChunkMesher.releaseMeshArrays(pm.result);
            arraysReleased = true;
            if (pm.genPermit) genMeshPermits.release();
            permitReleased = true;
            float upMs = (System.nanoTime() - tUp0) / 1_000_000f;
            float tailMs = upMs - midMs - delMs;
            RenderStats.drainTailMs += tailMs;
            if (tailMs > RenderStats.drainTailMaxMs) RenderStats.drainTailMaxMs = tailMs;
            RenderStats.drainUpMs += upMs;
            if (upMs > RenderStats.drainUpMaxMs) RenderStats.drainUpMaxMs = upMs;
            RenderStats.drainUploads++;
            meshCache.put(pm.key, mesh);
            mesh.blockVersionAtBuild = pm.result.blockVersionAtBuild;
            meshStates.remove(pm.key);
            consumeDirtyAgain(pm.key, pm.cx, pm.cz);

            if (delMs + upMs > 5f && tDrain0 - lastSlowLogNanos > 1_000_000_000L) {
                lastSlowLogNanos = tDrain0;
                long gcNow = 0;
                for (java.lang.management.GarbageCollectorMXBean b
                        : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
                    long c = b.getCollectionCount();
                    if (c >= 0) gcNow += c;
                }
                System.err.println(String.format(
                        "[renderer] slow drain iter %.1fms: delete=%.1f upload=%.1f"
                        + " [create=%.1f copy=%.1f upW=%.1f alloc=%.1f"
                        + " attrib=%.1f sub=%.1f mid=%.1f tail=%.1f midcpu=%.1f"
                        + " ctor=%.1f glue=%.1f]"
                        + " gcDelta=%d chunk=%d,%d",
                        delMs + upMs, delMs, upMs,
                        RenderStats.drainCreateMs - createPre,
                        RenderStats.drainCopyMs - copyPre,
                        RenderStats.drainUploadWholeMs - upWholePre,
                        RenderStats.drainAllocMs - allocPre,
                        RenderStats.drainAttribMs - attribPre,
                        RenderStats.drainSubMs - subPre,
                        midMs, tailMs, midCpuMs, ctorMs, iterResid,
                        gcNow - lastGcCountSeen, pm.cx, pm.cz));
                lastGcCountSeen = gcNow;
            }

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

            int[] selfRec = new int[8];
            System.arraycopy(pm.result.neighborLightVersions, 0, selfRec, 0, 4);
            System.arraycopy(pm.result.neighborBlockVersions, 0, selfRec, 4, 4);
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
        while (true) {
            Long key = deferredInvalidations.poll();
            if (key == null) break;
            long k = key;
            int dcx = (int) (k >>> 32);
            int dcz = (int) k;
            Chunk dchunk = world.getChunkIfLoaded(dcx, dcz);
            if (dchunk == null) { deferredInvalidationSet.remove(k); continue; }
            if (!neighborsReady(dcx, dcz)) {

                deferredInvalidations.add(key);
                break;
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

        int pendingNow = pendingUpdates.size() + pendingEditUpdates.size();
        RenderStats.genQueue = pendingNow;
        int buildsThisFrame = 0;
        int[][] offsets = getOffsetsSortedByDistance(renderRadius);
        long tDrawAccum = 0;

        boolean profileDrawSplit = net.openvoxel.engine.ui.DebugOverlay.isVisible();
        org.joml.Vector3d camPos = camera.getPosition();
        double camX = camPos.x, camY = camPos.y, camZ = camPos.z;
        transQueueLen = 0;

        for (int i = 0; i < offsets.length; i++) {
            int dx = offsets[i][0], dz = offsets[i][1];
            int cx = cameraChunkX + dx, cz = cameraChunkZ + dz;

            Chunk chunk = world.getChunkIfLoaded(cx, cz);
            if (chunk == null) continue;

            long key = pack(cx, cz);
            ChunkMesh mesh = meshCache.get(key);

            if (mesh == null && !meshStates.contains(key)
                    && buildsThisFrame < MAX_BUILDS_PER_FRAME
                    && neighborsReady(cx, cz)
                    && meshStates.add(key)) {
                if (submitMeshBuild(cx, cz, chunk, false)) {
                    buildsThisFrame++;
                } else {
                    meshStates.remove(key);
                }
            }

            if (mesh != null) {
                long tD0 = profileDrawSplit ? System.nanoTime() : 0L;
                drawMeshIfVisible(mesh, cx, cz, camX, camY, camZ, frustum,
                        ChunkMesh::drawOpaque);
                if (profileDrawSplit) tDrawAccum += System.nanoTime() - tD0;
            }
        }
        long tScan1 = System.nanoTime();
        RenderStats.ms[RenderStats.SCAN] = (tScan1 - tDrain1 - tDrawAccum) / 1_000_000f;
        RenderStats.ms[RenderStats.DRAW] = tDrawAccum / 1_000_000f;
        RenderStats.genBuilt = buildsThisFrame;
        staleMeshWatchdog();

        if (camera.isThirdPerson()) {
            org.joml.Vector3d wp = camera.getPosition();
            playerRenderer.render(REL_PLAYER_POS, wp.x, wp.y, wp.z,
                    playerBodyYaw, playerHeadYaw, camera.getPitch(),
                    walkPhase, walkAmount, localPose, projection, view);
        }
        if (extraRenderHook != null) extraRenderHook.accept(projection, view);

        drawPass(ChunkMesh::drawTranslucent);
        RenderStats.ms[RenderStats.TRANS] = (System.nanoTime() - tScan1) / 1_000_000f;
        long tClouds0 = System.nanoTime();
        net.openvoxel.engine.gfx.Gfx.get().useProgram(null);

        drawClouds(projection, view, effDay, overcast);
        RenderStats.ms[RenderStats.CLOUDS] = (System.nanoTime() - tClouds0) / 1_000_000f;
        long tPart0 = System.nanoTime();

        net.openvoxel.engine.particles.ParticleEngine.render(camera, projection, view);
        RenderStats.ms[RenderStats.PARTICLES] = (System.nanoTime() - tPart0) / 1_000_000f;
        long tMisc0 = System.nanoTime();

        if ((frameCounter++ & 31) == 0) {
            removeMesh(cameraChunkX, cameraChunkZ, renderRadius + 2);
        }
        if (isCameraInLiquid()) {
            net.openvoxel.engine.world.block.BlockType liquid = cameraLiquid();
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

    private void drawPass(java.util.function.Consumer<ChunkMesh> drawer) {
        net.openvoxel.engine.gfx.Gfx.get().setBlend(true);
        net.openvoxel.engine.gfx.Gfx.get().setPolygonOffset(-1f, true);

        shader.use();
        long t0 = System.nanoTime();
        for (int i = 0; i < transQueueLen; i++) {
            TransItem ti = transQueue.get(i);
            uploadChunkOffset(ti.relX, ti.relY, ti.relZ);
            ti.mesh.setProgram(shader.handle());
            drawer.accept(ti.mesh);
        }
        net.openvoxel.engine.gfx.Gfx.get().setPolygonOffset(-1f, false);
        net.openvoxel.engine.gfx.Gfx.get().setBlend(false);
        net.openvoxel.engine.gfx.Gfx.get().useProgram(null);
        RenderStats.transDrawMs = (System.nanoTime() - t0) / 1_000_000f;
    }

    private void drawMeshIfVisible(ChunkMesh mesh, int cx, int cz,
                                   double camX, double camY, double camZ,
                                   org.joml.FrustumIntersection frustum,
                                   java.util.function.Consumer<ChunkMesh> drawer) {
        RenderStats.chunksTested++;

        float relX = (float) (cx * (double) Chunk.SIZE - camX);
        float relY = (float) -(camY + Camera.EYE_OFFSET); // origin = eye
        float relZ = (float) (cz * (double) Chunk.SIZE - camZ);

        float yLo = relY + mesh.minY();
        float yHi = relY + mesh.maxY();
        if (!frustum.testAab(relX, yLo, relZ,
                relX + Chunk.SIZE, yHi, relZ + Chunk.SIZE)) {
            return;
        }
        RenderStats.chunksDrawn++;
        uploadChunkOffset(relX, relY, relZ);
        mesh.setProgram(shader.handle());
        drawer.accept(mesh);

        if (mesh.hasTranslucent()) {
            if (transQueueLen == transQueue.size()) transQueue.add(new TransItem());
            TransItem ti = transQueue.get(transQueueLen++);
            ti.mesh = mesh; ti.relX = relX; ti.relY = relY; ti.relZ = relZ;
        }
    }

    private void uploadChunkOffset(float relX, float relY, float relZ) {
        shader.uniform3f("uChunkOffset", relX, relY, relZ);
    }

    public void invalidateChunk(int cx, int cz, boolean priority) {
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

    private boolean submitMeshBuild(int cx, int cz, Chunk chunk, boolean priority) {
        if (!priority && !genMeshPermits.tryAcquire()) return false;
        (priority ? editPool : mesherPool).submit(() -> {
            try {
                ChunkMesher.Result result = mesher.mesh(cx, cz, chunk);
                ConcurrentLinkedQueue<PendingMesh> q = priority ? pendingEditUpdates : pendingUpdates;
                q.add(new PendingMesh(pack(cx, cz), cx, cz, result, !priority));
            } catch (Throwable t) {
                long key = pack(cx, cz);
                meshStates.remove(key);
                if (!priority) genMeshPermits.release();
                consumeDirtyAgain(key, cx, cz);
                System.err.println("[renderer] mesh failed for " + cx + "," + cz + ":");
                t.printStackTrace();
            }
        });
        return true;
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
        meshCache.removeIf((key, m) -> { m.delete(); return true; });
        meshStates.clear();
        dirtyAgainGen.clear();
        dirtyAgainEdit.clear();
        uploadedLightVersions.clear();
        pendingUpdates.clear();
        pendingEditUpdates.clear();
    }

    public void cleanup() {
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

        for (BlockType block : BlockType.values()) {
            block.forEachTexture(Texture::cleanup);
        }

        clearAllMeshes();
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
        BlockType type = BlockType.fromId(BlockState.typeId(state));
        if (type == BlockType.AIR) return;
        if (type.getShape() == net.openvoxel.engine.world.block.BlockShape.STAIRS) {
            drawStairOutline(h, state);
            return;
        }
        java.util.List<net.openvoxel.engine.physics.AABB> boxes =
            type.getShape().collisionBoxes(state);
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

    private void drawStairOutline(InputHandler.Hit h, long state) {
        int[] ks = net.openvoxel.engine.world.block.StairCorners.resolve(world, h.x, h.y, h.z, state);
        java.util.List<float[]> quads = FaceRenderer.stairQuadsState(
            BlockState.stairsFacing(state), BlockState.stairsUpside(state), ks[0], ks[1]);
        java.util.List<net.openvoxel.engine.physics.AABB> boxes =
            net.openvoxel.engine.world.block.StairCorners.collisionBoxes(world, h.x, h.y, h.z, state);

        final float EPS = 0.002f;
        final int[] cornerIdx = {0, 1, 2, 5};

        java.util.HashMap<Integer, java.util.ArrayList<int[]>> groups = new java.util.HashMap<>();
        java.util.HashMap<Integer, Integer> groupDir = new java.util.HashMap<>();

        for (float[] q : quads) {
            float[][] p = new float[4][3];
            for (int c = 0; c < 4; c++) {
                int s = cornerIdx[c] * 5;
                p[c][0] = q[s]; p[c][1] = q[s + 1]; p[c][2] = q[s + 2];
            }
            int planeAxis = 0;
            for (int a = 0; a < 3; a++) {
                boolean same = true;
                for (int c = 1; c < 4; c++) if (Math.abs(p[c][a] - p[0][a]) > 1e-4f) { same = false; break; }
                if (same) { planeAxis = a; break; }
            }
            float planeC = p[0][planeAxis];

            float dir;
            if (planeC < 0.5f - 1e-4f) dir = -1f;
            else if (planeC > 0.5f + 1e-4f) dir = 1f;
            else {
                float cx = (p[0][0] + p[1][0] + p[2][0] + p[3][0]) / 4f;
                float cy = (p[0][1] + p[1][1] + p[2][1] + p[3][1]) / 4f;
                float cz = (p[0][2] + p[1][2] + p[2][2] + p[3][2]) / 4f;
                float d = 4 * EPS;
                if (planeAxis == 0) cx += d; else if (planeAxis == 1) cy += d; else cz += d;
                dir = insideAny(boxes, cx, cy, cz) ? -1f : 1f;
            }

            int planeKey = planeAxis * 1024 + Math.round(planeC * 256f);
            for (int c = 0; c < 4; c++) {
                float[] a = p[c], b = p[(c + 1) & 3];
                int varAxis = -1;
                for (int ax = 0; ax < 3; ax++) {
                    if (ax != planeAxis && Math.abs(a[ax] - b[ax]) > 1e-4f) { varAxis = ax; break; }
                }
                if (varAxis < 0) continue;
                int fixedAxis = 3 - planeAxis - varAxis;
                int qa = Math.round(Math.min(a[varAxis], b[varAxis]) * 256f);
                int qb = Math.round(Math.max(a[varAxis], b[varAxis]) * 256f);
                int qf = Math.round(a[fixedAxis] * 256f);
                int lineKey = planeKey | (varAxis << 16) | (qf << 20);
                groups.computeIfAbsent(lineKey, k2 -> new java.util.ArrayList<>()).add(new int[]{qa, qb});
                groupDir.putIfAbsent(lineKey, dir > 0 ? 1 : -1);
            }
        }

        java.util.ArrayList<float[]> lines = new java.util.ArrayList<>(32);
        java.util.HashSet<Long> emitted = new java.util.HashSet<>();
        for (java.util.Map.Entry<Integer, java.util.ArrayList<int[]>> e : groups.entrySet()) {
            int key = e.getKey();
            int planeAxis = (key & 0xFFFF) / 1024;
            float planeC = ((key & 0xFFFF) % 1024) / 256f;
            int varAxis = (key >> 16) & 0xF;
            int fixedAxis = 3 - planeAxis - varAxis;
            float fixedC = ((key >> 20) & 0x1FF) / 256f;
            float dir = groupDir.get(key) * EPS;

            java.util.TreeMap<Integer, Integer> delta = new java.util.TreeMap<>();
            for (int[] iv : e.getValue()) {
                delta.merge(iv[0], 1, Integer::sum);
                delta.merge(iv[1], -1, Integer::sum);
            }
            int active = 0, open = -1;
            for (java.util.Map.Entry<Integer, Integer> ev : delta.entrySet()) {
                int coord = ev.getKey();
                active += ev.getValue();
                if ((active & 1) == 1 && open < 0) open = coord;
                else if ((active & 1) == 0 && open >= 0) {
                    float[] va = new float[3], vb = new float[3];
                    va[planeAxis] = planeC; vb[planeAxis] = planeC;
                    va[fixedAxis] = fixedC; vb[fixedAxis] = fixedC;
                    va[varAxis] = open / 256f; vb[varAxis] = coord / 256f;
                    long ka = packLocal(va), kb = packLocal(vb);
                    long canon = ka < kb ? (ka << 27) | kb : (kb << 27) | ka;
                    if (emitted.add(canon)) {
                        va[planeAxis] += dir; vb[planeAxis] += dir;
                        lines.add(new float[]{h.x + va[0], h.y + va[1], h.z + va[2],
                                              h.x + vb[0], h.y + vb[1], h.z + vb[2]});
                    }
                    open = -1;
                }
            }
        }

        int need = lines.size() * 6;
        if (hoverVerts == null || hoverVerts.length < need) {
            hoverVerts = new float[Math.max(need, 512)];
        }
        org.joml.Vector3d cam = camera.getPosition();
        float crx = (float) cam.x, cry = (float) (cam.y + Camera.EYE_OFFSET), crz = (float) cam.z;
        int i = 0;
        for (float[] l : lines) {
            hoverVerts[i++] = l[0] - crx; hoverVerts[i++] = l[1] - cry; hoverVerts[i++] = l[2] - crz;
            hoverVerts[i++] = l[3] - crx; hoverVerts[i++] = l[4] - cry; hoverVerts[i++] = l[5] - crz;
        }
        outline.draw(hoverVerts, i / 3, camera.getProjectionMatrix(), camera.getViewMatrix());
    }

    private static long packLocal(float[] v) {
        return ((long) Math.round(v[0] * 256f) << 18)
             | ((long) Math.round(v[1] * 256f) << 9)
             | Math.round(v[2] * 256f);
    }

    private static boolean insideAny(java.util.List<net.openvoxel.engine.physics.AABB> boxes,
                                     float x, float y, float z) {
        for (net.openvoxel.engine.physics.AABB b : boxes) {
            if (x >= b.minX - 1e-4f && x <= b.maxX + 1e-4f
                && y >= b.minY - 1e-4f && y <= b.maxY + 1e-4f
                && z >= b.minZ - 1e-4f && z <= b.maxZ + 1e-4f) return true;
        }
        return false;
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
                meshStates.remove(key);
                dirtyAgainGen.remove(key);
                dirtyAgainEdit.remove(key);
                uploadedLightVersions.remove(key);
            }
            return far;
        });
    }

    private final Map<Integer, int[][]> radiusOffsetCache = new HashMap<>();

    private int[][] getOffsetsSortedByDistance(int radius) {
        int[][] cached = radiusOffsetCache.get(radius);
        if (cached != null) return cached;

        final int size = (radius * 2 + 1) * (radius * 2 + 1);
        int[][] list = new int[size][2];
        int idx = 0;
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                list[idx][0] = dx;
                list[idx][1] = dz;
                idx++;
            }
        }
        Arrays.sort(list, Comparator.comparingInt(a -> a[0]*a[0] + a[1]*a[1]));
        radiusOffsetCache.put(radius, list);
        return list;
    }

    private boolean isCameraInLiquid() {
        return cameraLiquid() != null;
    }

    private net.openvoxel.engine.world.block.BlockType cameraLiquid() {
        int gx = (int)Math.floor(camera.getPosition().x);
        int gy = (int)Math.floor(camera.getPosition().y + 1);
        int gz = (int)Math.floor(camera.getPosition().z);
        AbstractBlock b = world.getBlock(gx, gy, gz);
        return (b != null && b.getType().isLiquid()) ? b.getType() : null;
    }

    private float underwaterDepthFactor() {
        int gx = (int)Math.floor(camera.getPosition().x);
        int gy = (int)Math.floor(camera.getPosition().y);
        int gz = (int)Math.floor(camera.getPosition().z);

        int search = 6;
        int y = gy;
        while (y < gy + search) {
            AbstractBlock b = world.getBlock(gx, y, gz);
            if (b == null || !b.getType().isLiquid()) break;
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
