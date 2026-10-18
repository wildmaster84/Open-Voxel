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
import org.lwjgl.opengl.GL30;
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

    private int vaoId;
    private int skyVao = 0, skyVbo = 0, overlayVao = 0, overlayVbo = 0;

    private int uProjection, uView, uModel, uBlockTexture, uDayFactor;
    private int uSkyProjection, uSkyView, uSkyTime, uSkySunDir, uSkyMoonDir, uSkyStars;
    private int uOverlayStrength, uOverlayColor;

    private final FloatBuffer matBuffer = MemoryUtil.memAllocFloat(16);

    // Reused per-frame temporaries — render() must not allocate (GC churn
    // shows up as frame-time spikes on the F3 overlay).
    private final Matrix4f tmpModel = new Matrix4f();
    private final Matrix4f tmpProjView = new Matrix4f();
    /** Own-player model position in camera space: feet are 1.6 below the eye. */
    private static final org.joml.Vector3f REL_PLAYER_POS =
            new org.joml.Vector3f(0f, (float) -Camera.EYE_OFFSET, 0f);
    private final FrustumIntersection tmpFrustum = new FrustumIntersection();
    private static final int[][] NB = {{0,-1},{0,1},{-1,0},{1,0}};
    private static final int[] OPP = {1, 0, 3, 2};

    private final Map<Long, ChunkMesh> meshCache = new HashMap<>();
    private final ConcurrentLinkedQueue<PendingMesh> pendingUpdates = new ConcurrentLinkedQueue<>();

    /** Debug-overlay stats (cheap, called at most a few times per second). */
    public int getMeshCount() { return meshCache.size(); }
    public int getPendingMeshCount() { return pendingUpdates.size(); }
    /** Block-edit remeshes — separate lane so player edits aren't starved by chunk generation. */
    private final ConcurrentLinkedQueue<PendingMesh> pendingEditUpdates = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<Long, Boolean> meshStates = new ConcurrentHashMap<>();
    private final Map<Long, int[]> uploadedLightVersions = new HashMap<>();

    private final AtomicInteger mesherThreadSeq = new AtomicInteger();
    private final ExecutorService mesherPool = Executors.newFixedThreadPool(
            Math.max(1, Runtime.getRuntime().availableProcessors() / 2), r -> {
        Thread t = new Thread(r, "chunk-mesher-" + mesherThreadSeq.incrementAndGet());
        t.setDaemon(true);
        return t;
    });
    /** Dedicated single-thread lane for player block edits — never queues behind generation. */
    private final ExecutorService editPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "chunk-edit-mesh");
        t.setDaemon(true);
        return t;
    });
    private final ChunkMesher mesher;

    private static final int MAX_UPLOADS_PER_FRAME = 4;
    private static final int MAX_BUILDS_PER_FRAME = 2;

    private final OutlineRenderer outline = new OutlineRenderer();
    private boolean showChunkBorders = false;
    private int frameCounter = 0;
    private float[] hoverVerts = null; // grown on demand, reused every frame
    private float[] borderVerts = null;

    // Debug player model (F5 third person).
    private final net.openvoxel.engine.character.PlayerRenderer playerRenderer = new net.openvoxel.engine.character.PlayerRenderer();

    /** Third-person player model renderer (own skin/model, later remote players). */
    public net.openvoxel.engine.character.PlayerRenderer getPlayerRenderer() { return playerRenderer; }

    /** Optional per-frame callback for extra world-space rendering
     *  (remote players). Runs after the world, before overlays. */
    public void setExtraRenderHook(java.util.function.BiConsumer<org.joml.Matrix4f, org.joml.Matrix4f> hook) {
        this.extraRenderHook = hook;
    }
    private java.util.function.BiConsumer<org.joml.Matrix4f, org.joml.Matrix4f> extraRenderHook;
    private float walkPhase = 0f, walkAmount = 0f;
    private double lastWalkPX = 0, lastWalkPZ = 0;
    /** Local player body pose (PlayerRenderer.POSE_*), set per tick by VoxelEngine. */
    private volatile int localPose = net.openvoxel.engine.character.PlayerRenderer.POSE_NORMAL;
    public void setLocalPose(int pose) { this.localPose = pose; }
    private boolean walkInit = false;
    // Head tracks the camera within a margin; the body only catches up when
    // the margin is exceeded or the player is walking (MC-style yaw split).
    private static final float HEAD_YAW_MARGIN = 55f;
    private float playerBodyYaw = 0f, playerHeadYaw = 0f;
    private boolean bodyYawInit = false;

    private static float wrapDeg(float d) {
        return ((d % 360f) + 540f) % 360f - 180f;
    }

    public void toggleChunkBorders() { showChunkBorders = !showChunkBorders; }

    private float timeOfDay01 = 0f;
    private volatile float currentDayFactor = 1f; // updated each frame for external queries
    private static final float DAY_LENGTH_SEC = 4f * 60f;

    private static final class PendingMesh {
        final long key;
        final int cx, cz;
        final ChunkMesher.Result result;
        PendingMesh(long key, int cx, int cz, ChunkMesher.Result result) {
            this.key = key;
            this.cx = cx;
            this.cz = cz;
            this.result = result;
        }
    }

    public Renderer(World world, Camera camera) {
        this.world = world;
        this.camera = camera;
        this.mesher = new ChunkMesher(world, VoxelEngine.getLightEngine());
        // Block face textures outlive renderers (they live on the BlockType
        // enum); re-upload any that cleanup() deleted on a previous world exit.
        net.openvoxel.engine.world.block.BlockType.reloadTextures();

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
        GL30.glClearColor(0.6f,0.6f,0.6f,1.0f);
        GL30.glEnable(GL30.GL_DEPTH_TEST);

        vaoId = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(vaoId);
        GL30.glBindVertexArray(0);
    }

    private void setupShaders() {
        String vertexSrc =
            "#version 330 core\n" +
            "layout(location = 0) in vec3 position;\n" +
            "layout(location = 1) in vec2 texCoord;\n" +
            "layout(location = 2) in float ao;\n" +
            "layout(location = 3) in float skylight;\n" +
            "layout(location = 4) in float blockLight;\n" +
            "out vec2 vTexCoord;\n" +
            "out float vAO;\n" +
            "out float vSkylight;\n" +
            "out float vBlockLight;\n" +
            "uniform mat4 projection;\n" +
            "uniform mat4 view;\n" +
            "uniform mat4 model;\n" +
            "void main() {\n" +
            "  gl_Position = projection * view * model * vec4(position, 1.0);\n" +
            "  vTexCoord = texCoord;\n" +
            "  vAO = ao;\n" +
            "  vSkylight = skylight;\n" +
            "  vBlockLight = blockLight;\n" +
            "}";
        String fragmentSrc =
            "#version 330 core\n" +
            "in vec2 vTexCoord;\n" +
            "in float vAO;\n" +
            "in float vSkylight;\n" +
            "in float vBlockLight;\n" +
            "out vec4 FragColor;\n" +
            "uniform sampler2D blockTexture;\n" +
            "uniform float uFrameOffset;\n" +
            "uniform float uFrameScale;\n" +
            "uniform float uDayFactor;\n" +
            "void main() {\n" +
            "  vec2 coord = vec2(vTexCoord.x, vTexCoord.y * uFrameScale + uFrameOffset);\n" +
            "  vec4 tex = texture(blockTexture, coord);\n" +
            "  if (tex.a <= 0.1) discard;\n" +
            "  float ao = clamp(vAO, 0.0, 1.0);\n" +
            // skylight is baked day-independent; day factor is applied here.
            "  float brightness = max(vSkylight * (0.2 + 0.8 * uDayFactor), vBlockLight) * ao;\n" +
            "  brightness = max(brightness, 0.12);\n" +
            "  FragColor = vec4(tex.rgb * brightness, tex.a);\n" +
            "}";

        shader = new ShaderProgram(vertexSrc, fragmentSrc);
    }

    private void cacheUniforms() {
        shader.use();
        int prog = shader.getProgramId();
        uProjection   = GL30.glGetUniformLocation(prog, "projection");
        uView         = GL30.glGetUniformLocation(prog, "view");
        uModel        = GL30.glGetUniformLocation(prog, "model");
        uBlockTexture = GL30.glGetUniformLocation(prog, "blockTexture");
        uDayFactor    = GL30.glGetUniformLocation(prog, "uDayFactor");
        if (uBlockTexture >= 0) GL30.glUniform1i(uBlockTexture, 0);
        GL30.glUseProgram(0);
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

        String vsrc =
            "#version 330 core\n" +
            "layout(location=0) in vec3 aPos;\n" +
            "out vec3 vDir;\n" +
            "uniform mat4 projection;\n" +
            "uniform mat4 view;\n" +
            "void main(){\n" +
            "  vDir = aPos;\n" +
            "  mat4 viewNoTrans = mat4(mat3(view));\n" +
            "  vec4 pos = projection * viewNoTrans * vec4(aPos, 1.0);\n" +
            "  gl_Position = vec4(pos.xy, pos.w, pos.w);\n" +
            "}";
        String fsrc =
            "#version 330 core\n" +
            "in vec3 vDir;\n" +
            "out vec4 FragColor;\n" +
            "uniform float uTime;\n" +
            "uniform vec3 uSunDir;\n" +
            "uniform vec3 uMoonDir;\n" +
            "uniform float uStars;\n" +
            "float dayAmount(float t){ float c = cos(6.2831853 * (fract(t) - 0.25)); return clamp((c+1.0)*0.5, 0.0, 1.0); }\n" +
            "float hash(vec3 p){ p = fract(p * 0.3183099 + vec3(0.1,0.2,0.3)); p += dot(p, p.yzx + 19.19); return fract(p.x * p.y * p.z * 93.533); }\n" +
            "float disc(vec3 dir, vec3 dirC, float r){ float d = acos(clamp(dot(dir, dirC), -1.0, 1.0)); float edge = 0.003; return smoothstep(r, r - edge, d); }\n" +
            "void main(){ vec3 dir = normalize(vDir); float y = clamp(dir.y*0.5+0.5, 0.0, 1.0); vec3 dayTop=vec3(0.45,0.70,1.00), dayHor=vec3(0.85,0.92,1.00); vec3 nTop=vec3(0.02,0.04,0.10), nHor=vec3(0.06,0.08,0.16); float dAmt = dayAmount(uTime); vec3 top = mix(nTop, dayTop, dAmt); vec3 hor = mix(nHor, dayHor, dAmt); vec3 col = mix(hor, top, pow(y, 1.2)); float sunMask = disc(dir, normalize(uSunDir), radians(2.8)); vec3 sunCol = vec3(1.0, 0.95, 0.82); col += sunCol * sunMask * dAmt * 2.0; float moonMask = disc(dir, normalize(uMoonDir), radians(2.1)); vec3 moonCol = vec3(0.95); col += moonCol * moonMask * (1.0 - dAmt) * 0.8; float starSeed = hash(floor(dir * 512.0)); float starOn = step(0.9975, starSeed); float tw = 0.5 + 0.5 * sin(6.28318 * (starSeed * 23.17 + uTime * 120.0)); float horizonFade = smoothstep(0.0, 0.25, y); float starVis = (1.0 - dAmt) * horizonFade; col += vec3(1.0) * starOn * tw * starVis * uStars; FragColor = vec4(col, 1.0); }";

        skyShader = new ShaderProgram(vsrc, fsrc);
        int prog = skyShader.getProgramId();
        uSkyProjection = GL30.glGetUniformLocation(prog, "projection");
        uSkyView       = GL30.glGetUniformLocation(prog, "view");
        uSkyTime       = GL30.glGetUniformLocation(prog, "uTime");
        uSkySunDir  = GL30.glGetUniformLocation(prog, "uSunDir");
        uSkyMoonDir = GL30.glGetUniformLocation(prog, "uMoonDir");
        uSkyStars   = GL30.glGetUniformLocation(prog, "uStars");

        skyVao = GL30.glGenVertexArrays();
        skyVbo = GL30.glGenBuffers();
        GL30.glBindVertexArray(skyVao);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, skyVbo);

        FloatBuffer buf = MemoryUtil.memAllocFloat(verts.length);
        buf.put(verts).flip();
        GL30.glBufferData(GL30.GL_ARRAY_BUFFER, buf, GL30.GL_STATIC_DRAW);
        MemoryUtil.memFree(buf);

        GL30.glEnableVertexAttribArray(0);
        GL30.glVertexAttribPointer(0, 3, GL30.GL_FLOAT, false, 3 * Float.BYTES, 0L);

        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
        GL30.glBindVertexArray(0);
    }

    private void setupUnderwaterOverlay() {
        float[] verts = { -1f, -1f,   3f, -1f,   -1f, 3f };
        overlayVao = GL30.glGenVertexArrays();
        overlayVbo = GL30.glGenBuffers();
        GL30.glBindVertexArray(overlayVao);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, overlayVbo);
        java.nio.FloatBuffer fb = org.lwjgl.BufferUtils.createFloatBuffer(verts.length);
        fb.put(verts).flip();
        GL30.glBufferData(GL30.GL_ARRAY_BUFFER, fb, GL30.GL_STATIC_DRAW);
        GL30.glEnableVertexAttribArray(0);
        GL30.glVertexAttribPointer(0, 2, GL30.GL_FLOAT, false, 2 * Float.BYTES, 0L);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
        GL30.glBindVertexArray(0);

        String v = "#version 330 core\nlayout(location=0) in vec2 aPos;\nvoid main(){ gl_Position = vec4(aPos, 0.0, 1.0); }";
        String f = "#version 330 core\nout vec4 FragColor;\nuniform vec3 uColor;\nuniform float uStrength;\nvoid main(){ FragColor = vec4(uColor, uStrength); }";

        overlayShader = new ShaderProgram(v, f);
        int prog = overlayShader.getProgramId();
        uOverlayColor    = GL30.glGetUniformLocation(prog, "uColor");
        uOverlayStrength = GL30.glGetUniformLocation(prog, "uStrength");
    }

    public void tick(float dt) {
        timeOfDay01 = (timeOfDay01 + (dt / DAY_LENGTH_SEC)) % 1.0f;

        // Walk cycle for the player model: phase advances with horizontal
        // speed, amount eases toward 1 while moving and 0 when still.
        {
            org.joml.Vector3d pos = camera.getPosition();
            if (!walkInit) { lastWalkPX = pos.x; lastWalkPZ = pos.z; walkInit = true; }
            double dx = pos.x - lastWalkPX, dz = pos.z - lastWalkPZ;
            lastWalkPX = pos.x; lastWalkPZ = pos.z;
            float speed = (float) (Math.sqrt(dx * dx + dz * dz) / Math.max(dt, 1e-4f));
            walkPhase += speed * dt * 2.2f;
            float target = Math.min(1f, speed / 4.3f);
            walkAmount += (target - walkAmount) * Math.min(1f, dt * 10f);

            // Body/head yaw split.
            float camYaw = -camera.getYaw();
            if (!bodyYawInit) { playerBodyYaw = camYaw; bodyYawInit = true; }
            float diff = wrapDeg(camYaw - playerBodyYaw);
            float follow = Math.min(1f, dt * 8f);
            if (walkAmount > 0.3f) {
                // Walking: body turns to face the travel direction.
                playerBodyYaw += diff * follow;
            } else if (Math.abs(diff) > HEAD_YAW_MARGIN) {
                // Standing: body only catches up past the margin.
                float targetYaw = camYaw - HEAD_YAW_MARGIN * Math.signum(diff);
                playerBodyYaw += wrapDeg(targetYaw - playerBodyYaw) * follow;
            }
            playerHeadYaw = wrapDeg(camYaw - playerBodyYaw);
        }

        // A block may share one AnimatedTexture across all 6 faces — update
        // each unique texture once.
        java.util.Set<Texture> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (BlockType type : BlockType.values()) {
            // Faces + model quads; rotated variants share refs (deduped by `seen`).
            type.forEachTexture(tex -> {
                if (tex instanceof AnimatedTexture && seen.add(tex)) {
                    ((AnimatedTexture) tex).update(dt);
                }
            });
        }
    }

    public void render(InputHandler input) {
        // floor (not int-cast) so -0.5 maps to chunk -1, not 0
        int cameraChunkX = (int) Math.floor(camera.getPosition().x) >> 4;
        int cameraChunkZ = (int) Math.floor(camera.getPosition().z) >> 4;
        int renderRadius = camera.getRenderDistance();

        GL30.glClear(GL30.GL_COLOR_BUFFER_BIT | GL30.GL_DEPTH_BUFFER_BIT);

        // Skybox first: it writes no depth, so opaque terrain draws over it
        // and translucent faces blend over it. (Drawing it last made the sky
        // paint over translucent faces at the horizon — both sit at depth 1.)
        drawSkybox();

        shader.use();

        Matrix4f projection = camera.getProjectionMatrix();
        Matrix4f view = camera.getViewMatrix();

        matBuffer.clear(); projection.get(matBuffer);
        GL30.glUniformMatrix4fv(uProjection, false, matBuffer);

        matBuffer.clear(); view.get(matBuffer);
        GL30.glUniformMatrix4fv(uView, false, matBuffer);

        matBuffer.clear(); tmpModel.identity().get(matBuffer);
        GL30.glUniformMatrix4fv(uModel, false, matBuffer);

        // Frustum culling: skip chunks entirely outside the view. At high
        // render distances the draw-call count (one per texture batch per
        // chunk) is the frame-time killer, not vertex count.
        FrustumIntersection frustum = tmpFrustum;
        frustum.set(projection.mul(view, tmpProjView));

        float day = dayAmount(timeOfDay01);
        currentDayFactor = day;
        if (uDayFactor >= 0) GL30.glUniform1f(uDayFactor, day);


        GL30.glBindVertexArray(vaoId);

        // Upload finished meshes (built on worker threads last frame).
        int uploads = 0;
        while (uploads < MAX_UPLOADS_PER_FRAME) {
            // Player edits first — never wait behind generation meshes.
            PendingMesh pm = pendingEditUpdates.poll();
            if (pm == null) pm = pendingUpdates.poll();
            if (pm == null) break;

            // Drop stale meshes: a newer block edit (or a later generation
            // mesh) superseded this one while it was in flight.
            Chunk nowChunk = world.getChunkIfLoaded(pm.cx, pm.cz);
            if (nowChunk != null && pm.result.blockVersionAtBuild != nowChunk.blockVersion()) {
                continue; // stale — a newer mesh is queued or will be
            }
            ChunkMesh oldMesh = meshCache.remove(pm.key);
            if (oldMesh != null) oldMesh.delete();

            ChunkMesh mesh = new ChunkMesh();
            for (Map.Entry<Texture, float[]> e : pm.result.opaque.entrySet()) {
                mesh.addOpaque(e.getKey(), e.getValue());
            }
            for (Map.Entry<Texture, float[]> e : pm.result.translucent.entrySet()) {
                mesh.addTranslucent(e.getKey(), e.getValue());
            }
            meshCache.put(pm.key, mesh);
            uploads++;

            // Forward: if a neighbor's skylight changed after this mesh was
            // built, the border vertices baked stale light — remesh once.
            for (int i = 0; i < 4; i++) {
                Chunk nb = world.getChunkIfLoaded(pm.cx + NB[i][0], pm.cz + NB[i][1]);
                int seen = pm.result.neighborLightVersions[i];
                if ((nb == null && seen != -1) || (nb != null && nb.skylightVersion() != seen)) {
                    invalidateChunk(pm.cx, pm.cz);
                    break;
                }
            }

            // Reverse: neighbors that meshed while THIS chunk was missing or
            // had older light must remesh now that we've uploaded.
            uploadedLightVersions.put(pm.key, pm.result.neighborLightVersions);
            Chunk self = world.getChunkIfLoaded(pm.cx, pm.cz);
            int selfVersion = (self != null) ? self.skylightVersion() : -1;
            for (int i = 0; i < 4; i++) {
                long nKey = pack(pm.cx + NB[i][0], pm.cz + NB[i][1]);
                int[] rec = uploadedLightVersions.get(nKey);
                if (rec == null) continue;
                if (rec[OPP[i]] != selfVersion) {
                    invalidateChunk(pm.cx + NB[i][0], pm.cz + NB[i][1]);
                }
            }
        }

        int buildsThisFrame = 0;
        int[][] offsets = getOffsetsSortedByDistance(renderRadius);

        for (int i = 0; i < offsets.length; i++) {
            int dx = offsets[i][0], dz = offsets[i][1];
            int cx = cameraChunkX + dx, cz = cameraChunkZ + dz;

            Chunk chunk = world.getChunkIfLoaded(cx, cz);
            if (chunk == null) continue;

            long key = pack(cx, cz);
            ChunkMesh mesh = meshCache.get(key);

            if (mesh == null && !meshStates.containsKey(key) && buildsThisFrame < MAX_BUILDS_PER_FRAME) {
                meshStates.put(key, Boolean.TRUE); // BUILDING
                final int fcx = cx, fcz = cz;
                mesherPool.submit(() -> {
                    try {
                        ChunkMesher.Result result = mesher.mesh(fcx, fcz, chunk);
                        pendingUpdates.add(new PendingMesh(pack(fcx, fcz), fcx, fcz, result));
                    } catch (Throwable t) {
                        // Without this, a meshing exception leaves the chunk
                        // stuck in BUILDING forever — a permanent hole.
                        meshStates.remove(pack(fcx, fcz));
                        System.err.println("[renderer] mesh failed for " + fcx + "," + fcz + ":");
                        t.printStackTrace();
                    }
                });
                buildsThisFrame++;
            }

            if (mesh != null) {
                drawMeshIfVisible(mesh, cx, cz, frustum, ChunkMesh::drawOpaque);
            }
        }

        drawPass(offsets, cameraChunkX, cameraChunkZ, frustum, mesh -> mesh.drawTranslucent());

        GL30.glBindVertexArray(0);
        GL30.glUseProgram(0);

        // Mesh eviction: full-cache sweep, no need to run every frame.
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
            if (h != null) drawHoverOutline(h);
        }
        // F5: render own body in third person (debug player model).
        if (camera.isThirdPerson()) {
            // Camera-relative: the model sits at the camera origin minus eye
            // height (the view matrix carries no translation anymore).
            org.joml.Vector3d wp = camera.getPosition();
            playerRenderer.render(REL_PLAYER_POS, wp.x, wp.y, wp.z,
                    playerBodyYaw, playerHeadYaw, camera.getPitch(),
                    walkPhase, walkAmount, localPose, projection, view);
        }
        // Remote players (game client hooks this in on world join).
        if (extraRenderHook != null) extraRenderHook.accept(projection, view);
        if (showChunkBorders) drawChunkBorders();
        if (!camera.isThirdPerson() && !net.openvoxel.engine.ui.UIManager.get().hasActiveGUIs()) {
            drawCrosshair();
        }
    }

    /** MC-style center crosshair: shows exactly where the block pick ray
     *  lands. Drawn through the fixed-pipeline 2D path after the world pass
     *  so it never fights the 3D depth buffer. */
    private void drawCrosshair() {
        long window = net.openvoxel.engine.ui.UIManager.get().getWindow();
        int[] w = new int[1], h = new int[1];
        org.lwjgl.glfw.GLFW.glfwGetWindowSize(window, w, h);
        float cx = w[0] * 0.5f, cy = h[0] * 0.5f;
        final float arm = 5f, thick = 1.5f;

        net.openvoxel.engine.ui.GLUIRenderer.setup2DRendering(w[0], h[0]);
        // MC's crosshair: white with inverted-blend so it stays visible on
        // any background; plain alpha-white is fine here and matches the UI.
        net.openvoxel.engine.ui.GLUIRenderer.drawRect(cx - thick, cy - arm, thick * 2, arm * 2, 1f, 1f, 1f, 0.75f);
        net.openvoxel.engine.ui.GLUIRenderer.drawRect(cx - arm, cy - thick, arm * 2, thick * 2, 1f, 1f, 1f, 0.75f);
        net.openvoxel.engine.ui.GLUIRenderer.restore3DRendering();
    }

    /** Draws every cached, frustum-visible chunk mesh through {@code drawer}.
     *  The opaque and translucent passes were copy-paste twins. */
    private void drawPass(int[][] offsets, int cameraChunkX, int cameraChunkZ,
                          org.joml.FrustumIntersection frustum,
                          java.util.function.Consumer<ChunkMesh> drawer) {
        for (int i = 0; i < offsets.length; i++) {
            int cx = cameraChunkX + offsets[i][0], cz = cameraChunkZ + offsets[i][1];
            ChunkMesh mesh = meshCache.get(pack(cx, cz));
            if (mesh != null) drawMeshIfVisible(mesh, cx, cz, frustum, drawer);
        }
    }

    private void drawMeshIfVisible(ChunkMesh mesh, int cx, int cz,
                                   org.joml.FrustumIntersection frustum,
                                   java.util.function.Consumer<ChunkMesh> drawer) {
        // Camera-relative: the view matrix carries no translation, so chunk
        // meshes (chunk-local vertices) are placed by a per-chunk model
        // matrix whose translation is computed in f64 and cast to f32 —
        // precision never degrades with distance from origin.
        org.joml.Vector3d cam = camera.getPosition();
        float relX = (float) (cx * (double) Chunk.SIZE - cam.x);
        float relY = (float) -(cam.y + Camera.EYE_OFFSET); // origin = eye
        float relZ = (float) (cz * (double) Chunk.SIZE - cam.z);
        if (!frustum.testAab(relX, relY, relZ,
                relX + Chunk.SIZE, relY + Chunk.HEIGHT, relZ + Chunk.SIZE)) {
            return;
        }
        matBuffer.clear();
        tmpModel.identity().translation(relX, relY, relZ).get(matBuffer);
        GL30.glUniformMatrix4fv(uModel, false, matBuffer);
        mesh.setProgram(shader.getProgramId());
        drawer.accept(mesh);
    }

    /** @param priority true for player block edits (fast lane), false for generation. */
    public void invalidateChunk(int cx, int cz, boolean priority) {
        meshStates.remove(pack(cx, cz)); // allow rebuild
        Chunk chunk = world.getChunkIfLoaded(cx, cz);
        if (chunk == null) return;
        (priority ? editPool : mesherPool).submit(() -> {
            try {
                ChunkMesher.Result result = mesher.mesh(cx, cz, chunk);
                ConcurrentLinkedQueue<PendingMesh> q = priority ? pendingEditUpdates : pendingUpdates;
                q.add(new PendingMesh(pack(cx, cz), cx, cz, result));
            } catch (Throwable t) {
                // Without this, a meshing exception leaves the chunk
                // stuck in BUILDING forever — a permanent hole.
                meshStates.remove(pack(cx, cz));
                System.err.println("[renderer] mesh failed for " + cx + "," + cz + ":");
                t.printStackTrace();
            }
        });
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
        for (ChunkMesh m : meshCache.values()) m.delete();
        meshCache.clear();
        meshStates.clear();
        uploadedLightVersions.clear();
        pendingUpdates.clear();
        pendingEditUpdates.clear();
    }

    public void cleanup() {
        // Was never called before — leaked the outline shader/VBO and the
        // UI font texture + glyph buffer across world re-enters.
        outline.dispose();
        playerRenderer.dispose();
        net.openvoxel.engine.ui.GLUIRenderer.cleanup();

        if (skyShader != null) skyShader.delete();
        if (skyVbo != 0) GL30.glDeleteBuffers(skyVbo);
        if (skyVao != 0) GL30.glDeleteVertexArrays(skyVao);

        if (overlayShader != null) overlayShader.delete();
        if (overlayVbo != 0) GL30.glDeleteBuffers(overlayVbo);
        if (overlayVao != 0) GL30.glDeleteVertexArrays(overlayVao);

        shader.delete();

        for (BlockType block : BlockType.values()) {
            block.forEachTexture(Texture::cleanup);
        }

        clearAllMeshes();
        MemoryUtil.memFree(matBuffer);
        GL30.glDeleteVertexArrays(vaoId);
        mesherPool.shutdownNow();
        editPool.shutdownNow();
    }

    private void drawSkybox() {
        Matrix4f proj = camera.getProjectionMatrix();
        Matrix4f view = camera.getViewMatrix();

        GL30.glEnable(GL30.GL_DEPTH_TEST);
        GL30.glDepthMask(false);
        GL30.glDepthFunc(GL30.GL_LEQUAL);

        skyShader.use();

        matBuffer.clear(); proj.get(matBuffer);
        GL30.glUniformMatrix4fv(uSkyProjection, false, matBuffer);

        matBuffer.clear(); view.get(matBuffer);
        GL30.glUniformMatrix4fv(uSkyView, false, matBuffer);

        GL30.glUniform1f(uSkyTime, timeOfDay01);

        double ang = 2.0 * Math.PI * (timeOfDay01 - 0);
        float sy = (float) Math.sin(ang);
        float sz = (float) Math.cos(ang);

        GL30.glUniform3f(uSkySunDir,  0f, sy, sz);
        GL30.glUniform3f(uSkyMoonDir, 0f, -sy, -sz);

        GL30.glUniform1f(uSkyStars, 5.0f);

        GL30.glBindVertexArray(skyVao);
        GL30.glDrawArrays(GL30.GL_TRIANGLES, 0, 36);
        GL30.glBindVertexArray(0);

        GL30.glUseProgram(0);

        GL30.glDepthFunc(GL30.GL_LESS);
        GL30.glDepthMask(true);
    }

    /** MC-style hover outline: wireframe of the block's actual collision boxes. */
    private void drawHoverOutline(InputHandler.Hit h) {
        long state = world.getState(h.x, h.y, h.z);
        BlockType type = BlockType.fromId(BlockState.typeId(state));
        // Stale hit: block was broken between pick and draw — AIR would
        // outline a phantom full cube.
        if (type == BlockType.AIR) return;
        if (type.getShape() == net.openvoxel.engine.world.block.BlockShape.STAIRS) {
            drawStairOutline(h, state);
            return;
        }
        java.util.List<net.openvoxel.engine.physics.PhysicsEngine.AABB> boxes =
            type.getShape().collisionBoxes(state);
        if (boxes.isEmpty()) return;

        final float EPS = 0.002f;
        int need = boxes.size() * 24 * 3;
        if (hoverVerts == null || hoverVerts.length < need) {
            hoverVerts = new float[Math.max(need, 512)];
        }
        float[] verts = hoverVerts;
        int i = 0;
        // Camera-relative outline (view matrix has no translation; origin = eye).
        org.joml.Vector3d cam = camera.getPosition();
        double crx = cam.x, cry = cam.y + Camera.EYE_OFFSET, crz = cam.z;
        for (net.openvoxel.engine.physics.PhysicsEngine.AABB b : boxes) {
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

    /**
     * Stairs: outline the MERGED shape, not each collision box. Every face
     * quad contributes its 4 edges; within a coplanar group, segments covered
     * an even number of times are interior box seams and cancel (interval
     * sweep, so partial overlaps cancel too); identical crease segments from
     * two planes dedupe to one line. Result: a corner stair reads as one
     * continuous shape instead of stacked voxels.
     */
    private void drawStairOutline(InputHandler.Hit h, long state) {
        int[] ks = net.openvoxel.engine.world.block.StairCorners.resolve(world, h.x, h.y, h.z, state);
        java.util.List<float[]> quads = FaceRenderer.stairQuadsState(
            BlockState.stairsFacing(state), BlockState.stairsUpside(state), ks[0], ks[1]);
        java.util.List<net.openvoxel.engine.physics.PhysicsEngine.AABB> boxes =
            net.openvoxel.engine.world.block.StairCorners.collisionBoxes(world, h.x, h.y, h.z, state);

        final float EPS = 0.002f;
        final int[] cornerIdx = {0, 1, 2, 5}; // v0,v1,v2,v3 in the 6-vert quad

        java.util.HashMap<Integer, java.util.ArrayList<int[]>> groups = new java.util.HashMap<>();
        java.util.HashMap<Integer, Integer> groupDir = new java.util.HashMap<>();

        for (float[] q : quads) {
            float[][] p = new float[4][3];
            for (int c = 0; c < 4; c++) {
                int s = cornerIdx[c] * 5;
                p[c][0] = q[s]; p[c][1] = q[s + 1]; p[c][2] = q[s + 2];
            }
            // Quad plane: the axis whose coord is constant across all corners.
            int planeAxis = 0;
            for (int a = 0; a < 3; a++) {
                boolean same = true;
                for (int c = 1; c < 4; c++) if (Math.abs(p[c][a] - p[0][a]) > 1e-4f) { same = false; break; }
                if (same) { planeAxis = a; break; }
            }
            float planeC = p[0][planeAxis];

            // Outward offset direction: away from the solid interior (the
            // collision boxes are the solid oracle for mid-block planes).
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

        // Sweep each coplanar line group: keep odd-coverage sub-segments.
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
                    // Dedupe creases: identical segments appear in two planes.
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
        // Camera-relative (view matrix has no translation; origin = eye).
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

    private static boolean insideAny(java.util.List<net.openvoxel.engine.physics.PhysicsEngine.AABB> boxes,
                                     float x, float y, float z) {
        for (net.openvoxel.engine.physics.PhysicsEngine.AABB b : boxes) {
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

    /** F3+B: red wireframe grid on every chunk border within view. Vertical
     *  pillars every block + horizontal rings at y=0/HEIGHT. Rebuilt per
     *  frame from the camera position (lines move with the player). */
    private void drawChunkBorders() {
        int ccx = (int) Math.floor(camera.getPosition().x) >> 4;
        int ccz = (int) Math.floor(camera.getPosition().z) >> 4;
        int r = camera.getRenderDistance();
        // 4 edges x 16 pillars (1 segment each, 2 verts x 3 floats = 6)
        // + 2 rings (y=0, y=HEIGHT) x 4 segments each (6 floats per segment).
        int pillarsPerChunk = 4 * Chunk.SIZE; // 4 edges, one pillar per block
        int vertsPerChunk = pillarsPerChunk * 6 + 2 * 4 * 6;
        int need = (2 * r + 1) * (2 * r + 1) * vertsPerChunk;
        if (borderVerts == null || borderVerts.length < need) {
            borderVerts = new float[need];
        }
        float[] v = borderVerts;
        int i = 0;
        // Camera-relative (view matrix has no translation; origin = eye).
        org.joml.Vector3d cam = camera.getPosition();
        double crx = cam.x, cry = cam.y + Camera.EYE_OFFSET, crz = cam.z;
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                int cx = ccx + dx, cz = ccz + dz;
                float x0 = (float) (cx * 16.0 - crx), z0 = (float) (cz * 16.0 - crz);
                float x1 = x0 + 16f, z1 = z0 + 16f;
                float y0 = (float) -cry, y1 = (float) (Chunk.HEIGHT - cry);
                // Vertical pillars along all 4 edges.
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

    /** F3+L: force a clean relight of this chunk + its 4 neighbors — clears
     *  stale light so the next rebuild converges across the border (debug
     *  tool for cross-chunk light seams). */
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

    private void removeMesh(int centerCx, int centerCz, int radius) {
        meshCache.entrySet().removeIf(e -> {
            long key = e.getKey();
            int cx = (int) (key >> 32);
            int cz = (int) (key & 0xFFFFFFFFL);
            boolean far = Math.abs(cx - centerCx) > radius || Math.abs(cz - centerCz) > radius;
            if (far) {
                e.getValue().delete();
                meshStates.remove(key);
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

    /** Liquid block type at the camera eye, or null when dry. */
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

        GL30.glDisable(GL30.GL_DEPTH_TEST);
        GL30.glEnable(GL30.GL_BLEND);
        GL30.glBlendFunc(GL30.GL_SRC_ALPHA, GL30.GL_ONE_MINUS_SRC_ALPHA);

        overlayShader.use();
        GL30.glUniform3f(uOverlayColor, r, g, b);
        GL30.glUniform1f(uOverlayStrength, Math.min(strength, 0.8f));

        GL30.glBindVertexArray(overlayVao);
        GL30.glDrawArrays(GL30.GL_TRIANGLES, 0, 3);
        GL30.glBindVertexArray(0);
        GL30.glUseProgram(0);

        GL30.glDisable(GL30.GL_BLEND);
        GL30.glEnable(GL30.GL_DEPTH_TEST);
    }

    private static long pack(int cx, int cz) { return net.openvoxel.engine.world.ChunkKey.key(cx, cz); }

    /** Current day-light factor (0..1), for external lighting queries (falling blocks etc). */
    public float getDayFactor() { return currentDayFactor; }
}
