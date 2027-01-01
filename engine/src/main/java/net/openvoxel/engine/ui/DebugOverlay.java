package net.openvoxel.engine.ui;

import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.rendering.Renderer;
import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;

import java.lang.management.ManagementFactory;

import java.util.ArrayList;
import java.util.List;
import net.openvoxel.engine.world.block.Block;

public final class DebugOverlay {

    private static volatile float frameMs1, frameMs5, frameMs15;
    private static volatile float worstFrameMs;
    private static float worstAccum;
    private static int frameCount;

    private static volatile float phaseRenderMs, phaseUiMs, phaseTickMs, phaseSwapMs;

    public static void setPhases(float renderMs, float uiMs, float tickMs, float swapMs) {
        phaseRenderMs = lerp(phaseRenderMs, renderMs, 0.10f);
        phaseUiMs = lerp(phaseUiMs, uiMs, 0.10f);
        phaseTickMs = lerp(phaseTickMs, tickMs, 0.10f);
        phaseSwapMs = lerp(phaseSwapMs, swapMs, 0.10f);
    }

    private static boolean visible = false;
    private static long lastRefresh;
    private static final List<String> lines = new ArrayList<>(32);
    private static final List<String> tmp = new ArrayList<>(32);

    private DebugOverlay() {}

    public static boolean isVisible() { return visible; }

    public static void toggle() {
        visible = !visible;
        if (visible) lastRefresh = 0;
    }

    public static void onFrame(float frameTimeSec) {
        float ms = frameTimeSec * 1000f;
        frameMs1 = lerp(frameMs1, ms, 0.10f);
        frameMs5 = lerp(frameMs5, ms, 0.02f);
        frameMs15 = lerp(frameMs15, ms, 0.004f);
        if (ms > worstAccum) worstAccum = ms;
        frameCount++;
    }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }

    public static void render(VoxelEngine engine) {
        if (!visible) return;

        long now = System.nanoTime();
        if (now - lastRefresh > 250_000_000L) {
            lastRefresh = now;
            worstFrameMs = worstAccum;
            worstAccum = 0;
            refresh(engine);
        }

        int[] aspect = new int[]{1280, 720};
        long win = net.openvoxel.engine.ui.UIManager.get().getWindow();
        if (win != 0) {
            int[] w = new int[1], h = new int[1];
            org.lwjgl.glfw.GLFW.glfwGetWindowSize(win, w, h);
            aspect[0] = w[0]; aspect[1] = h[0];
        }
        GLUIRenderer.setup2DRendering(aspect[0], aspect[1]);

        float x = 6f, y = 6f;
        float lineH = GLUIRenderer.getFontHeight() + 2f;
        float panelW = 0, panelH = lineH * lines.size() + GLUIRenderer.getFontHeight() + 8f;
        for (String s : lines) panelW = Math.max(panelW, GLUIRenderer.getTextWidth(s) + 12f);

        GLUIRenderer.drawPanel(x, y, panelW, panelH, 0.03f, 0.03f, 0.05f, 0.65f);
        y += GLUIRenderer.getFontHeight() + 4f; x += 6f;
        for (String s : lines) {
            GLUIRenderer.drawText(s, x, y, 0.92f, 0.92f, 0.95f, 1f);
            y += lineH;
        }

        GLUIRenderer.restore3DRendering();
    }

    private static void refresh(VoxelEngine engine) {
        lines.clear();

        Runtime rt = Runtime.getRuntime();
        long usedMb = (rt.totalMemory() - rt.freeMemory()) >> 20;
        long totalMb = rt.totalMemory() >> 20;
        long maxMb = rt.maxMemory() >> 20;

        double fps = frameMs1 > 0.01 ? 1000.0 / frameMs1 : 0;
        lines.add(String.format("OpenVoxel %s (F3 to hide)", engine.getVersion()));
        lines.add(String.format("FPS: %.0f  frames/1s: %.1f  frames/5s: %.1f  frames/15s: %.1f",
                fps, frameMs1, frameMs5, frameMs15));
        lines.add(String.format("Worst frame: %.1f ms (%s)", worstFrameMs,
                worstFrameMs > 100 ? "SPIKE" : worstFrameMs > 50 ? "slow" : "ok"));
        lines.add(String.format("Phases: render %.1f | ui %.1f | tick %.1f | sync-wait %.1f ms",
                phaseRenderMs, phaseUiMs, phaseTickMs, phaseSwapMs));
        lines.add(String.format("Work/frame: %.1f ms (render+ui+tick, excludes vsync)",
                phaseRenderMs + phaseUiMs + phaseTickMs));

        lines.add(String.format("Mem: %d / %d MB (max %d MB)", usedMb, totalMb, maxMb));
        lines.add(String.format("CPU cores: %d   JVM threads: %d", rt.availableProcessors(),
                ManagementFactory.getThreadMXBean().getThreadCount()));
        lines.add(String.format("Load avg: %s", ManagementFactory.getOperatingSystemMXBean()
                .getSystemLoadAverage() >= 0
                ? String.format("%.2f", ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage())
                : "n/a (Windows)"));

        World world = engine.getWorld();
        Renderer renderer = engine.getRenderer();
        Camera cam = engine.getCamera();
        if (world != null && cam != null) {
            var pos = cam.getPosition();
            lines.add(String.format("XYZ: %.2f / %.2f / %.2f  (chunk %d, %d)",
                    pos.x, pos.y, pos.z, (int) Math.floor(pos.x) >> 4, (int) Math.floor(pos.z) >> 4));
            lines.add(String.format("Facing: %s   Seed: %d", cam.getFacing(), world.getSeed()));
        lines.add(String.format("Sky: time %.3f  local %d  server %d  clouds %.2f  weather %d",
                net.openvoxel.engine.rendering.SkyState.timeOfDay01(),
                net.openvoxel.engine.rendering.SkyState.ticks(),
                net.openvoxel.engine.rendering.SkyState.serverTicks(),
                net.openvoxel.engine.rendering.SkyState.cloudCover(),
                net.openvoxel.engine.particles.Weather.get()));
            lines.add(String.format("Chunks loaded: %d", world.getChunks().size()));
            if (renderer != null) {
        lines.add(String.format("Rend %.2fms | GC %.1fms | sky %.2f drn %.2f scn %.2f drw %.2f trn %.2f cld %.2f prt %.2f mcs %.2f",
                net.openvoxel.engine.rendering.RenderStats.totalMs,
                net.openvoxel.engine.rendering.RenderStats.gcMs,
                net.openvoxel.engine.rendering.RenderStats.emaMs[0],
                net.openvoxel.engine.rendering.RenderStats.emaMs[1],
                net.openvoxel.engine.rendering.RenderStats.emaMs[2],
                net.openvoxel.engine.rendering.RenderStats.emaMs[3],
                net.openvoxel.engine.rendering.RenderStats.emaMs[4],
                net.openvoxel.engine.rendering.RenderStats.emaMs[5],
                net.openvoxel.engine.rendering.RenderStats.emaMs[6],
                net.openvoxel.engine.rendering.RenderStats.emaMs[7]));
        lines.add(String.format("Draws %d (trn %d, trnDraw %.2fms) | chunks %d/%d | texBinds %d | uni %d (+%d skipped) | q %d inv %d built %d",
                net.openvoxel.engine.rendering.RenderStats.drawCalls,
                net.openvoxel.engine.rendering.RenderStats.transDraws,
                net.openvoxel.engine.rendering.RenderStats.transDrawMs,
                net.openvoxel.engine.rendering.RenderStats.chunksDrawn,
                net.openvoxel.engine.rendering.RenderStats.chunksTested,
                net.openvoxel.engine.rendering.RenderStats.texBinds,
                net.openvoxel.engine.rendering.RenderStats.uniIssued,
                net.openvoxel.engine.rendering.RenderStats.uniSkipped,
                net.openvoxel.engine.rendering.RenderStats.genQueue,
                net.openvoxel.engine.rendering.RenderStats.genInvalidated,
                net.openvoxel.engine.rendering.RenderStats.genBuilt));
        lines.add(String.format("Terrain occlusion: %d hidden | visibility plan: %s",
                net.openvoxel.engine.rendering.RenderStats.chunksOccluded,
                net.openvoxel.engine.rendering.RenderStats.visibilityRebuilt ? "rebuilt" : "reused"));
        lines.add(String.format("Terrain meshes: %d/%d MiB | radius: %d/%d%s",
                net.openvoxel.engine.rendering.RenderStats.meshResidentBytes>>20,
                net.openvoxel.engine.rendering.RenderStats.meshBudgetBytes>>20,
                net.openvoxel.engine.rendering.RenderStats.meshRadius,
                net.openvoxel.engine.rendering.RenderStats.meshRequestedRadius,
                net.openvoxel.engine.rendering.RenderStats.meshRadius<net.openvoxel.engine.rendering.RenderStats.meshRequestedRadius?" (memory limit)":""));
        if(engine.getMemoryViewDistanceCap()!=Integer.MAX_VALUE)
            lines.add("World heap safety radius: "+engine.getMemoryViewDistanceCap()+" (setting unchanged)");
        if (net.openvoxel.engine.rendering.RenderStats.worstTotal > 0) {
            lines.add(String.format("Worst %.2fms (%df ago): sky %.2f drn %.2f scn %.2f drw %.2f trn %.2f cld %.2f prt %.2f mcs %.2f | GC %.1f | draws %d chunks %d/%d texB %d uni %d q %d inv %d",
                    net.openvoxel.engine.rendering.RenderStats.worstTotal,
                    net.openvoxel.engine.rendering.RenderStats.worstAge,
                    net.openvoxel.engine.rendering.RenderStats.worstSecs[0],
                    net.openvoxel.engine.rendering.RenderStats.worstSecs[1],
                    net.openvoxel.engine.rendering.RenderStats.worstSecs[2],
                    net.openvoxel.engine.rendering.RenderStats.worstSecs[3],
                    net.openvoxel.engine.rendering.RenderStats.worstSecs[4],
                    net.openvoxel.engine.rendering.RenderStats.worstSecs[5],
                    net.openvoxel.engine.rendering.RenderStats.worstSecs[6],
                    net.openvoxel.engine.rendering.RenderStats.worstSecs[7],
                    net.openvoxel.engine.rendering.RenderStats.worstGcMs,
                    net.openvoxel.engine.rendering.RenderStats.worstDrawCalls,
                    net.openvoxel.engine.rendering.RenderStats.worstChunksDrawn,
                    net.openvoxel.engine.rendering.RenderStats.worstChunksTested,
                    net.openvoxel.engine.rendering.RenderStats.worstTexBinds,
                    net.openvoxel.engine.rendering.RenderStats.worstUniIssued,
                    net.openvoxel.engine.rendering.RenderStats.worstGenQueue,
                    net.openvoxel.engine.rendering.RenderStats.worstGenInvalidated)
                    + String.format(" | trnD %d trnDraw %.2fms",
                    net.openvoxel.engine.rendering.RenderStats.worstTransDraws,
                    net.openvoxel.engine.rendering.RenderStats.worstTransDrawMs));
        }
        lines.add(String.format("Meshes cached: %d   pending: %d",
                        renderer.getMeshCount(), renderer.getPendingMeshCount()));
            }
            lines.add(String.format("Block height: %d", Chunk.HEIGHT));

            if (cam.getInputHandler() != null) {
                var hit = cam.getInputHandler().pickBlockFromCamera();
                if (hit != null) {
                    long state = world.getState(hit.x, hit.y, hit.z);
                    Block t = BlockRegistry.byId(BlockState.typeId(state));
                    int boxes = t.isSolid() ? t.collisionBoxes(state).size() : 0;
                    lines.add(String.format("Target: %s @ %d %d %d  state=0x%X  solid=%b  colBoxes=%d",
                            t.getName(), hit.x, hit.y, hit.z, state, t.isSolid(), boxes));
                } else {
                    lines.add("Target: none");
                }

                if (engine.getPhysics() != null) {
                    var inside = engine.getPhysics().debugOverlaps(1.8f);
                    lines.add("Inside: " + (inside.isEmpty() ? "-" : String.join(" | ", inside)));
                }
            }
        }

        tmp.clear();
        DebugInfo.collect(tmp);
        if (!tmp.isEmpty()) {
            lines.add("");
            lines.addAll(tmp);
        }
    }
}
