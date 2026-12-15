package net.openvoxel.engine;

import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.character.PlayerRenderer;
import net.openvoxel.engine.ui.ChatHud;
import net.openvoxel.engine.ui.GLUIRenderer;

import net.openvoxel.engine.rendering.Renderer;
import net.openvoxel.engine.ui.StatusHud;
import net.openvoxel.engine.ui.UIManager;
import net.openvoxel.engine.ui.DebugOverlay;
import net.openvoxel.engine.world.AbstractBlock;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockShape;
import net.openvoxel.engine.world.block.BlockType;
import net.openvoxel.engine.world.block.LiquidProperties;
import net.openvoxel.engine.world.block.BlockPlacement;
import net.openvoxel.engine.world.block.BlockPlacement.PlacementContext;
import net.openvoxel.engine.events.GameEventManager;
import net.openvoxel.engine.events.player.ClickEvent;
import net.openvoxel.engine.input.InputHandler;
import net.openvoxel.engine.input.InputHandler.Hit;
import net.openvoxel.engine.light.LightEngine;
import net.openvoxel.engine.physics.PhysicsEngine;
import net.openvoxel.engine.rendering.Camera;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import net.openvoxel.engine.entity.Entity;
import net.openvoxel.engine.entity.PlayerEntity;
import net.openvoxel.engine.item.Material;

public class VoxelEngine {
	private static VoxelEngine engine;
	private long window;
	private final int WIDTH = 1280;
	private final int HEIGHT = 720;
	// World-side systems: null while in menu mode (see enterWorld/exitWorld).
	private Renderer renderer;
	private World world;
	private Camera camera;
	private PlayerEntity localPlayer;
	private InputHandler input;
	private PhysicsEngine physics;
	private static LightEngine lightEngine;
	private boolean worldActive = false;

	/**
	 * When set (multiplayer), block edits are routed here instead of being
	 * applied locally; the sink's echo (BLOCK_UPDATE) applies them.
	 */
	public interface BlockEditSink {
		boolean applyBlockEdit(int x, int y, int z, AbstractBlock block);
	}
	private BlockEditSink blockEditSink;
	private Runnable worldTickHook; // per game tick, world-active only (net position updates)
    private Runnable exitToMenuHandler; // game-provided "back to main menu" action
	private Runnable frameHook; // per frame, render thread, always (menu included)

	public void setBlockEditSink(BlockEditSink sink) { this.blockEditSink = sink; }
    public void setWorldTickHook(Runnable hook) { this.worldTickHook = hook; }

    /** Fired on any in-world left/right click (attack/use) â€” client sends the
     *  interact swing to the server from this hook. */
    private Runnable interactHook;
    public void setInteractHook(Runnable hook) { this.interactHook = hook; }
    public void fireInteract() { if (interactHook != null) interactHook.run(); }

    /** Latest pose flag byte (Protocol.POSE_*), refreshed per game tick. */
    private volatile int lastPoseFlags;
    public int getPoseFlags() { return lastPoseFlags; }
    /** Sneak edge while riding → the net layer asks the server to dismount. */
    private volatile Runnable rideDismountHook;
    private boolean prevCrouch;
    public void setRideDismountHook(Runnable hook) { rideDismountHook = hook; }
	public void setExitToMenuHandler(Runnable handler) { this.exitToMenuHandler = handler; }
	public Runnable getExitToMenuHandler() { return exitToMenuHandler; }

	/** Chat send hook â€” the client installs this to route submissions to the
	 *  server (or the integrated singleplayer loopback). Null in pure
	 *  singleplayer-less engine use; chat then just echoes locally. */
	private java.util.function.Consumer<String> chatSendHook;

	public void setChatSendHook(java.util.function.Consumer<String> hook) { this.chatSendHook = hook; }

	/** Net-thread → render-thread handoff for things that mutate GL-adjacent
	 *  state (camera snaps on SPAWN). Same discipline as the chunk-edit queue. */
	private final java.util.Queue<Runnable> mainThreadTasks = new java.util.concurrent.ConcurrentLinkedQueue<>();
	public void runOnMainThread(Runnable r) { mainThreadTasks.offer(r); }

	/** Death-screen respawn: the server owns health now, so R sends a
	 *  RESPAWN request instead of resetting locally. */
	private Runnable respawnRequestHook;
	public void setRespawnRequestHook(Runnable hook) { this.respawnRequestHook = hook; }

	/** Called by ChatScreen on submit. */
	public void sendChat(String message) {
		if (chatSendHook != null) {
			chatSendHook.accept(message);
		} else {
			ChatHud.addLine("<You> " + message);
		}
	}

    /** Runs once when the frame loop exits (window X, stop()), BEFORE the GL
     *  context is destroyed in cleanup(). The game uses it to disconnect /
     *  save the singleplayer world ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Â quit paths that skip exitToMenuHandler
     *  (window close) would otherwise lose unsaved chunks. */
    private Runnable shutdownHook;
	private Runnable worldEnterHook; // after camera/input/renderer exist (per world join)
	public void setWorldEnterHook(Runnable hook) { this.worldEnterHook = hook; }
    public void setShutdownHook(Runnable hook) { this.shutdownHook = hook; }
	public void setFrameHook(Runnable hook) { this.frameHook = hook; }
	private boolean running = true;
	int vsync = 0;
	int renderDistance = 4;
	private String version = "dev";
	/** Run once after init, before the first frame ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Â window and GL are up. */
	private Runnable firstFrameHook;
	private GameEventManager eventManager;

	public VoxelEngine(int vsync, int renderDistance) {
		this.vsync = vsync;
		this.renderDistance = renderDistance;
		// Settings own the distance once attached; the launch-profile value
		// only seeds them (see Settings.attach). Unattached (standalone
		// engine) keeps the constructor value.
		if (Settings.get().isAttached()) {
			this.renderDistance = Settings.get().renderDistance;
		}
		engine = this;
	}

	/** Server view-distance cap (from HELLO_ACK). The effective distance is
	 *  min(settings request, server cap) — a client can never see further
	 *  than the server streams. Integer.MAX_VALUE = no server / not joined. */
	private int serverViewDistanceCap = Integer.MAX_VALUE;

	public void setServerViewDistanceCap(int cap) {
		this.serverViewDistanceCap = cap;
		applyRenderDistance();
	}

	public int getServerViewDistanceCap() {
		return serverViewDistanceCap;
	}

	/** Recompute the live camera distance from Settings + server cap. */
	public void applyRenderDistance() {
		int effective = effectiveRenderDistance();
		if (camera == null) {
			renderDistance = effective;
		} else {
			camera.setRenderDistance(effective);
		}
		// The server must stream/prune chunks by the SAME distance the
		// client unloads by, or sentChunks drifts out of sync with what
		// the client actually holds — permanent holes when walking back.
		if (renderDistanceListener != null) renderDistanceListener.accept(effective);
	}

	private java.util.function.IntConsumer renderDistanceListener;
	/** Client layer hook: called with the effective distance whenever it
	 *  changes, so the client can tell the server (SET_RENDER_DISTANCE). */
	public void setRenderDistanceListener(java.util.function.IntConsumer listener) {
		this.renderDistanceListener = listener;
	}

	private int effectiveRenderDistance() {
		int requested = Settings.get().renderDistance > 0
				? Settings.get().renderDistance : renderDistance;
		return Math.max(2, Math.min(requested, serverViewDistanceCap));
	}

	/** Shown in the window title. Callers (game client) set their own version. */
	public void setVersion(String v) { this.version = v; }
	public String getVersion() { return version; }
	/** Menu screens need the window to exist; this runs after initBase,
	 *  on the render thread, replacing the old spin-and-poll thread. */
	public void setFirstFrameHook(Runnable hook) { this.firstFrameHook = hook; }

	public void start() {
		initGLFW();
		initBase();
		registerEvents();
		if (firstFrameHook != null) firstFrameHook.run();
		loop();
		cleanup();
	}

	private void initGLFW() {
		GLFWErrorCallback.createPrint(System.err).set();
		if (!GLFW.glfwInit()) {
			throw new IllegalStateException("Unable to initialize GLFW");
		}
		// Backend-driven window hints (surface/context needs differ per
		// backend; no-op while only OpenGL exists). Before the window.
		net.openvoxel.engine.gfx.GfxFactory.configureWindowHints();
		window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "Open-Voxel Engine", MemoryUtil.NULL, MemoryUtil.NULL);
		if (window == MemoryUtil.NULL) {
			throw new RuntimeException("Failed to create GLFW window");
		}
		setWindowIcon();
		if (net.openvoxel.engine.gfx.GfxFactory.needsGlContext()) {
			GLFW.glfwMakeContextCurrent(window);
			GL.createCapabilities();
			GLFW.glfwSwapInterval(this.vsync); // GL context config; Vulkan uses FIFO present (vsync)
		}
		// Backend selection (Settings.renderer): OpenGL now, Vulkan later.
		// Created after GL capabilities so the GL backend can probe them;
		// the handle is how the backend presents (endFrame).
		net.openvoxel.engine.gfx.GfxFactory.create(window);

	}

    /** Toggle vsync at runtime (GL: swap interval; Vulkan: present mode).. */
    public void setVsync(boolean on) {
        this.vsync = on ? 1 : 0;
        net.openvoxel.engine.gfx.GfxFactory.active().setVsync(on);
    }

	/** Sets the window/taskbar icon from textures/icon.png (classpath or disk). */
	private void setWindowIcon() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			IntBuffer w = stack.mallocInt(1);
			IntBuffer h = stack.mallocInt(1);
			IntBuffer ch = stack.mallocInt(1);
			org.lwjgl.stb.STBImage.stbi_set_flip_vertically_on_load(false);
			ByteBuffer pixels = null;
			try (java.io.InputStream in = VoxelEngine.class.getClassLoader().getResourceAsStream("textures/icon.png")) {
				if (in != null) {
					byte[] data = in.readAllBytes();
					ByteBuffer buf = MemoryUtil.memAlloc(data.length);
					buf.put(data).flip();
					pixels = org.lwjgl.stb.STBImage.stbi_load_from_memory(buf, w, h, ch, 4);
					MemoryUtil.memFree(buf);
				}
			}
			if (pixels == null) return; // icon optional; keep default
			// NB: stack-allocated ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Â do NOT close/free this buffer (heap corruption).
			org.lwjgl.glfw.GLFWImage.Buffer icons = org.lwjgl.glfw.GLFWImage.malloc(1, stack);
			icons.width(w.get(0)).height(h.get(0)).pixels(pixels);
			GLFW.glfwSetWindowIcon(window, icons);
			org.lwjgl.stb.STBImage.stbi_image_free(pixels);
		} catch (Exception e) { System.out.println("[window] icon not set: " + e.getMessage()); }
	}

	/** Window + UI only ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â no world. The game opens its menu screens now. */
	private void initBase() {
		eventManager = new GameEventManager();
		UIManager.get().setWindow(window);
		installMenuInput();
        // NOTE: the sampling profiler is NOT started here anymore. On JDK 11
        // every Thread.getAllStackTraces() sample is a GLOBAL SAFEPOINT —
        // running it "always on" at ~15ms period put a stop-the-world pause
        // in the game 65x/second (up to 15ms each when worker threads were
        // slow to reach a poll), which WAS the exploration fps-drop bug.
        // The F6 profiler screen starts it on open and stops it on close.
	}

	/**
	 * Menu-mode input routing. In-game input lives in InputHandler (created in
	 * enterWorld, which POLLS keys/buttons rather than registering callbacks,
	 * so these stay installed) ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â gate on !worldActive so a press is never
	 * handled twice (once here, once by the in-game poll).
	 */
	private void installMenuInput() {
		GLFW.glfwSetInputMode(window, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_NORMAL);
		// Resize handling lives here (process lifetime), not in InputHandler ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â
		// InputHandler only exists while a world is active, so in menu mode the
		// viewport never tracked the window and layouts broke on resize.
		// glfwSet*Callback returns the PREVIOUS callback: free it, or every
		// world-exit -> installMenuInput cycle leaks the old native thunks.
		freeCallback(GLFW.glfwSetFramebufferSizeCallback(window, (win, w, h) -> {
		net.openvoxel.engine.gfx.Gfx.get().viewport(0, 0, w, h);
			if (camera != null) camera.setAspect(w, h);
		}));
		freeCallback(GLFW.glfwSetMouseButtonCallback(window, (win, button, action, mods) -> {
			// GUI clicks route here in both modes ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â the in-game poll only
			// handles block clicks when NO GUI is open, so nothing is double-fired.
			if (action == GLFW.GLFW_PRESS && UIManager.get().hasActiveGUIs()) {
				double[] cx = new double[1], cy = new double[1];
				GLFW.glfwGetCursorPos(window, cx, cy);
				UIManager.get().onMouseClick((int) cx[0], (int) cy[0], button);
			}
		}));
		freeCallback(GLFW.glfwSetKeyCallback(window, (win, key, scancode, action, mods) -> {
			if (action == GLFW.GLFW_PRESS && UIManager.get().hasActiveGUIs()) {
				UIManager.get().onKeyPress(key);
			}
		}));
		freeCallback(GLFW.glfwSetCharCallback(window, (win, codepoint) -> {
			if (UIManager.get().hasActiveGUIs()) {
				UIManager.get().onCharTyped(codepoint);
			}
		}));
		freeCallback(GLFW.glfwSetScrollCallback(window, (win, dx, dy) -> {
			if (UIManager.get().hasActiveGUIs()) {
				double[] cx = new double[1], cy = new double[1];
				GLFW.glfwGetCursorPos(window, cx, cy);
				UIManager.get().onScroll((int) cx[0], (int) cy[0], dy);
			}
		}));
		GLFW.glfwSetCursorPosCallback(window, null); // no mouse-look in menu mode
		// InputHandler installed a focus callback (mouse re-baseline on
		// tab-out); free its thunk like the others above.
		freeCallback(GLFW.glfwSetWindowFocusCallback(window, null));
	}

	/** Creates world-side systems and switches the loop to in-game rendering. */
	public void enterWorld(long seed) {
		exitWorld(); // no-op if already in menu mode
		enterWorld(new World(seed));
	}

	/** Enters an externally-provided world (e.g. a network-fed RemoteWorld). */
	public void enterWorld(World w) {
		exitWorld(); // no-op if already in menu mode
		world = w;
		localPlayer = new PlayerEntity();
		world.addEntity(localPlayer);
		// Spawn point is set by the caller (server welcome / world enter).
		// Health is server-authoritative (HEALTH packets) â€” no local sim
		// state to reset.
		spawnPoint.set(0, 80, 0);
		lightEngine = new LightEngine();
		camera = new Camera(WIDTH, HEIGHT, 95, this.renderDistance, world);
		physics = new PhysicsEngine(world, camera);
		input = new InputHandler(window, camera, physics, this);
		renderer = new Renderer(world, camera);
		worldActive = true;
		if (worldEnterHook != null) worldEnterHook.run();
	}

	/** Tears down world-side systems, back to menu mode. */
	public void exitWorld() {
		if (!worldActive) return;
		worldActive = false;
		worldTickHook = null;
		blockEditSink = null;
		UIManager.get().closeAll();
		installMenuInput();
		renderer.cleanup();
		renderer = null;
		lightEngine = null; // don't leak a stale engine into the next world
		input = null;
		physics = null;
		camera = null;
		if (world != null && localPlayer != null) world.removeEntity(localPlayer.entityId);
		localPlayer = null;
		if (world != null) world.close(); // stop the chunk-gen pool before dropping the world
		world = null;
	}

	public boolean isWorldActive() { return worldActive; }
	public World getWorld() { return world; }
	/** The local player as an entity (position synced from the camera each frame). */
	public PlayerEntity getLocalPlayer() { return localPlayer; }
	public Camera getCamera() { return camera; }
	public Renderer getRenderer() { return renderer; }
	public PhysicsEngine getPhysics() { return physics; }
	public void stop() { running = false; }

	/** World simulation rate (Hz). Public: FallingBlockEntity integrates its
	 *  trajectory at the same rate - one constant, no drift. */
	public static final float WORLD_TICK_RATE = 20.0f;

	private void loop() {
	    final float GAME_TICK_RATE = 60.0f;
	    final float GAME_DT = 1.0f / GAME_TICK_RATE;
	    final int   MAX_GAME_TICKS_PER_FRAME = 5;

	    final float WORLD_DT = 1.0f / WORLD_TICK_RATE; // engine-wide constant
	    final int   MAX_WORLD_TICKS_PER_FRAME = 2;

	    double lastTime = GLFW.glfwGetTime();
	    float gameAccum  = 0f;
	    float worldAccum = 0f;
	    float renderAccum = 0f;

	    int frames = 0;
	    double lastFpsTime = lastTime;

    net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
    while (!GLFW.glfwWindowShouldClose(window) && running) {
    	long tRender0 = System.nanoTime();
    	// beginFrame acquires the backbuffer; false = surface unavailable
    	// (minimized / swapchain out of date on Vulkan): skip drawing and
    	// presenting, but keep ticking + input so the sim doesn't stall.
    	boolean drew = gfx.beginFrame();
    	if (drew) {
    		if (worldActive) {
    			renderer.render(input);
    		} else {
    			// Menu mode: flat backdrop, screens draw on top.
    			gfx.setClearColor(0.11f, 0.11f, 0.13f, 1.0f);
    			gfx.clear(true, true);
    				// Sound keeps running in menus (UI clicks, music): no
    				// camera, just drain plays + reap finished voices.
    				net.openvoxel.engine.audio.SoundEngine.update(null, GAME_DT);
    		}
    	}
        long tRender1 = System.nanoTime();
        if (drew) {
        StatusHud.render(this);
        ChatHud.render(this);
        UIManager.get().render();
        DebugOverlay.render(this);
        }
    	long tUi = System.nanoTime();
	        
	        double now = GLFW.glfwGetTime();
	        float frameTime = (float) (now - lastTime);
	        lastTime = now;

        if (frameTime > 0.25f) frameTime = 0.25f;
        ChatHud.tick(frameTime);

	        gameAccum  += frameTime;
	        worldAccum += frameTime;
	        renderAccum += frameTime;

        frames++;
        if (frameHook != null) frameHook.run();
        DebugOverlay.onFrame(frameTime);
        if (now - lastFpsTime >= 1.0) {
	        	if (worldActive) {
	            org.joml.Vector3d pos = camera.getPosition();
		            String title = String.format(
		                "Open-Voxel Engine - %s | FPS: %d | Pos: (%d, %d, %d) | Chunks: %s | Facing: %s",
		                version, frames,
		                (int) pos.x, (int) pos.y, (int) pos.z,
            world.getChunks().size(),
		                camera.getFacing()
		            );
		            GLFW.glfwSetWindowTitle(window, title);
	        	} else {
	        		GLFW.glfwSetWindowTitle(window, "Open-Voxel - " + version + " | FPS: " + frames);
	        	}
	            frames = 0;
	            lastFpsTime = now;
	        }

	        if (worldActive) input.sampleInput();

	        int gameTicks = 0;
	        while (gameAccum >= GAME_DT && gameTicks < MAX_GAME_TICKS_PER_FRAME) {
        if (worldActive) {
            // Dead players are fully frozen: no WASD, no jump/gravity drift.
            boolean dead = localPlayer != null && localPlayer.dead;
            // Riding/sitting: position is owned elsewhere (the vehicle, or
            // the seat the server put us on); input and physics are
            // suspended except the sneak edge, which asks to stand up.
            Entity vehicle = localPlayer != null ? localPlayer.getVehicle() : null;
            boolean riding = vehicle != null;
            boolean sitting = !riding && localPlayer != null && localPlayer.isSitting();
            if (riding) {
                vehicle.seatPosition(0, localPlayer.position);
                physics.resetFall();
            }
            if (riding || sitting) {
                if (input.isCrouchPressed() && !prevCrouch && rideDismountHook != null)
                    rideDismountHook.run();
            } else if (!dead) {
                input.applyMovement(GAME_DT);
                physics.tick(GAME_DT, input.isJumpPressed(), input.isCrouchPressed());
            }
            prevCrouch = input.isCrouchPressed();
            // Body pose for the player model (third person + network flags):
            // riding/sitting wins over crouch over airborne over sprint.
            boolean locked = riding || sitting;
            int poseFlags = dead ? 0
                    : (riding ? Protocol.POSE_RIDING : 0)
                    | (sitting ? Protocol.POSE_SITTING : 0)
                    | (input.isCrouchPressed() && !locked ? Protocol.POSE_CROUCH : 0)
                    | (!locked && !physics.isOnGround() ? Protocol.POSE_AIRBORNE : 0)
                    | (input.isSprintPressed() && !locked ? Protocol.POSE_SPRINT : 0);
            lastPoseFlags = poseFlags;
            if (renderer != null) renderer.setLocalPose(
                    (poseFlags & Protocol.POSE_RIDING) != 0 ? PlayerRenderer.POSE_RIDE
                    : (poseFlags & Protocol.POSE_SITTING) != 0 ? PlayerRenderer.POSE_SIT
                    : (poseFlags & Protocol.POSE_CROUCH) != 0 ? PlayerRenderer.POSE_CROUCH
                    : (poseFlags & Protocol.POSE_AIRBORNE) != 0 ? PlayerRenderer.POSE_AIRBORNE
                    : (poseFlags & Protocol.POSE_SPRINT) != 0 ? PlayerRenderer.POSE_RUN
                    : PlayerRenderer.POSE_NORMAL);
 	            renderer.tick(GAME_DT);
 	            for (Runnable task = mainThreadTasks.poll(); task != null; task = mainThreadTasks.poll()) {
 	                try { task.run(); } catch (Throwable t) { System.err.println("[engine] main-thread task " + task.getClass().getName() + " threw:"); t.printStackTrace(); }
 	            }
 	            if (worldTickHook != null) worldTickHook.run();
	        }
	            UIManager.get().tick((long)(GAME_DT * 1000));

            gameAccum -= GAME_DT;
            gameTicks++;
        }

        int worldTicks = 0;
        while (worldAccum >= WORLD_DT && worldTicks < MAX_WORLD_TICKS_PER_FRAME) {
		if (worldActive) world.tick(camera); // can be slow, but capped
		if (worldActive) {
			// Local player entity mirrors the camera (camera drives physics);
			// all entities get their world tick here.
			localPlayer.position.set(camera.getPosition());
			localPlayer.yaw = camera.getYaw();
			localPlayer.pitch = camera.getPitch();
			world.tickEntities();
		}
              worldAccum -= WORLD_DT;
	            worldTicks++;
	        }
    	long tTick = System.nanoTime();
        

        if (drew) gfx.endFrame(); // present (was glfwSwapBuffers)
        GLFW.glfwPollEvents();
    	long tSwap = System.nanoTime();
    		DebugOverlay.setPhases(
    			(tRender1 - tRender0) / 1_000_000f,
    			(tUi - tRender1) / 1_000_000f,
    			(tTick - tUi) / 1_000_000f,
    			(tSwap - tTick) / 1_000_000f);

	        
	    }
	    // Loop ended (window close or stop()): let the game save/disconnect
	    // while the GL context is still alive (exitWorld does GL teardown).
	    if (shutdownHook != null) {
	        try { shutdownHook.run(); }
	        catch (Exception e) { System.out.println("[shutdown] hook failed: " + e.getMessage()); e.printStackTrace(); }
	    }
	}

        // ------------------------------------------------------------------
    // Health is server-authoritative (protocol v6): the server computes
    // liquid damage, regen, and death, then pushes HEALTH packets. The
    // client displays and requests — it never decides.
    // ------------------------------------------------------------------
    /** Respawn point (set on world enter / server welcome / SPAWN). */
    private final org.joml.Vector3d spawnPoint = new org.joml.Vector3d();

    /** R key on the death screen: ask the server for a respawn. */
    public void respawnLocalPlayer() {
        if (respawnRequestHook != null) respawnRequestHook.run();
    }

    /** Server pushed authoritative health (HEALTH packet). */
    public void applyServerHealth(float health, boolean dead) {
        if (localPlayer == null) return;
        localPlayer.health = health;
        localPlayer.dead = dead;
    }

    /** Server force-positioned us (SPAWN packet, respawn). */
    public void applyServerSpawn(double x, double y, double z) {
        applyServerSpawn(x, y, z, true);
    }

    /** Server force-positioned us. {@code isRespawn} also moves the respawn
     *  point (plugin teleports pass false — they don't move your spawn). */
    public void applyServerSpawn(double x, double y, double z, boolean isRespawn) {
        // Reject garbage: non-finite coordinates poison physics. X/Z have no
        // hard ceiling below int block coords (±2^31), so they clamp only to
        // a sanity band below int-cast saturation; Y clamps to the world's
        // real vertical bounds (0..Chunk.HEIGHT-1), not a stale -64..320.
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return;
        final double LIMIT = 2_000_000_000.0; // below int-cast saturation
        x = Math.max(-LIMIT, Math.min(LIMIT, x));
        z = Math.max(-LIMIT, Math.min(LIMIT, z));
        y = Math.max(0, Math.min(Chunk.HEIGHT - 1, y));
        if (isRespawn) spawnPoint.set(x, y, z);
        if (camera != null) camera.setPosition(x, y, z);
        // A teleport cancels the fall — carrying velocityY across a long
        // jump slams you into the ground at the destination.
        if (physics != null) physics.resetFall();
    }

    /** Records the respawn point (server welcome / world enter). */
    public void setSpawnPoint(double x, double y, double z) {
        spawnPoint.set(x, y, z);
    }

	public void cleanup() {
		if (renderer != null) renderer.cleanup();
		net.openvoxel.engine.audio.SoundEngine.destroy();
		GLUIRenderer.disposeFont();
		// Free the menu-input Callback thunks (glfwSet*Callback returns the
		// previous callback; freeing it releases the native trampoline the
		// debug allocator otherwise reports as leaked at exit).
		freeCallback(GLFW.glfwSetFramebufferSizeCallback(window, null));
		freeCallback(GLFW.glfwSetMouseButtonCallback(window, null));
		freeCallback(GLFW.glfwSetKeyCallback(window, null));
		freeCallback(GLFW.glfwSetCharCallback(window, null));
		freeCallback(GLFW.glfwSetScrollCallback(window, null));
		freeCallback(GLFW.glfwSetWindowFocusCallback(window, null));
		// Backend device objects (Vulkan) must die before the window/surface.
		net.openvoxel.engine.gfx.GfxFactory.disposeActive();
		GLFW.glfwDestroyWindow(window);
		GLFW.glfwTerminate();
		GLFW.glfwSetErrorCallback(null).free();
	}

	private static void freeCallback(org.lwjgl.system.Callback cb) {
		if (cb != null) cb.free();
	}

	public GameEventManager getEventManager() {
		return eventManager;
	}

	/** World rule: y=0 is the unbreakable floor layer. */
private static final int MIN_BREAKABLE_Y = 1;

	public void registerEvents() {
		eventManager.register(ClickEvent.class, e -> {
			if (!worldActive) return;
			if (localPlayer != null && localPlayer.dead) return; // no interaction on the death screen

			// Right-click item use runs before anything block-shaped: it must
			// work on a miss (a rod cast at the sky) and it takes priority over
			// block interaction. PLACE_BLOCK is deliberately NOT consumed here
			// so it falls through to the placement path below.
			if (e.type == ClickEvent.ClickType.RIGHT && useHeldItem(e)) return;

			final int x = e.worldX, y = e.worldY, z = e.worldZ;
			if (!e.onBlock) return; // air click: no block to interact with or place against
			if (y < 0 || y >= Chunk.HEIGHT) return;

			switch (e.type) {
				case LEFT: {
					if (y >= MIN_BREAKABLE_Y) {
						final long broken = getStateAt(x, y, z);
						applyEdit(x, y, z, new AbstractBlock(BlockType.AIR));
						final BlockType bt = BlockType.fromId(BlockState.typeId(broken));
						// Multi-cell structures clean up their other halves
						// (doors remove the opposite half).
						bt.onBroken(editSink(), x, y, z, broken);
					}
					return;
				}
				case MIDDLE: {
					camera.pickBlock();
					return;
				}
				case RIGHT: {
				final Hit h = camera.getInputHandler().pickBlockFromCamera();
				final long clickedState = h != null ? getStateAt(h.x, h.y, h.z)
						: BlockState.make(BlockType.AIR.getId());
				// Right-click interaction first (doors toggle, any hand).
				if (h != null) {
					final BlockType clickedType = BlockType.fromId(BlockState.typeId(clickedState));
					if (clickedType.onUse(editSink(), h.x, h.y, h.z, clickedState)) return;
				}

					final AbstractBlock inHand = camera.getBlockInHand();
				final BlockType t = inHand.getType();
				if (t == null || t == BlockType.AIR) return;
				if (h == null) return;

				final PlacementContext ctx = new PlacementContext(
						h.nx, h.ny, h.nz, h.fx, h.fy, h.fz,
						camera.getFacingReversed().ordinal());

				// Merge into the CLICKED cell first (slab doubling): clicking
				// a slab's own face targets the adjacent cell (the air above a
				// bottom slab), so the merge must run against the slab we
				// actually clicked, not the empty cell beside it.
				final long clickedMerged = t.placeIntoExisting(editSink(), h.x, h.y, h.z, clickedState, ctx);
				if (clickedMerged != -1L) {
					applyEdit(h.x, h.y, h.z, new AbstractBlock(clickedMerged));
					return;
				}

				// Placement goes into the cell adjacent to the clicked
					// face Ã¢â‚¬â€ only when that cell accepts it.
					final int px = h.x + h.nx, py = h.y + h.ny, pz = h.z + h.nz;
					if (py < 0 || py >= Chunk.HEIGHT) return;
					final long target = getStateAt(px, py, pz);
					final BlockType tt = BlockType.fromId(BlockState.typeId(target));
					// Occupied cell: a merge hook that knows how to combine
					// with the existing content (slabs doubling) runs FIRST;
					// otherwise the block may still replace non-solid
					// content (liquids, plants, torches) per its policy.
					if (tt != BlockType.AIR) {
						final long merged = t.placeIntoExisting(editSink(), px, py, pz, target, ctx);
						if (merged != -1L) {
							applyEdit(px, py, pz, new AbstractBlock(merged));
							return;
						}
						if (!BlockPlacement.canReplaceInto(t, tt, target)) return;
					}
					if (camera.getInputHandler().intersectsPlayer(px, py, pz)) return;

					if (!t.canPlaceAt(editSink(), px, py, pz)) return;
					if (!BlockPlacement.footingOk(t, editSink(), px, py, pz)) return;

					final long placed = t.computePlacementState(ctx, BlockState.make(t.getId()));
					applyEdit(px, py, pz, new AbstractBlock(placed));
					t.onPlaced(editSink(), px, py, pz, placed);
					return;
				}
			}
		});
	}

	// ------------------------------------------------------------------
	// Item use (right-click). The behavior comes from the held Material:
	//   PLACE_BLOCK     not consumed - falls through to block placement
	//   PLACE_ENTITY    itemUseHook spawns behaviorTarget (a rod's bobber)
	//   OPEN_INVENTORY  itemUseHook opens the container named by behaviorTarget
	//   NONE            nothing
	// ------------------------------------------------------------------

	/** Right-click item-use hook: (held material, click) -> consumed.
	 *  Wired by the game, which dispatches on the material's behavior. Unset
	 *  means non-block items are inert. PLACE_BLOCK never reaches it - block
	 *  placement owns that path. */
	public volatile java.util.function.BiPredicate<Material, ClickEvent> itemUseHook;

	/** Supplies the Material of the stack in the player's main hand, or null.
	 *  The client wires this to its inventory; when unset (or null) the block
	 *  in hand is used, which covers every creative block item. */
	public volatile java.util.function.Supplier<Material> heldMaterialProvider;

	/** Material of the held stack: the provider's answer, else the block in
	 *  hand as its implicit place-block item. Null when the hand is empty. */
	public Material getHeldMaterial() {
		java.util.function.Supplier<Material> p = heldMaterialProvider;
		if (p != null) {
			Material m = p.get();
			if (m != null) return m;
		}
		final AbstractBlock inHand = camera.getBlockInHand();
		final BlockType t = inHand != null ? inHand.getType() : null;
		if (t == null || t == BlockType.AIR) return null;
		return Material.registerBlockItem(t);
	}

	/** Runs the held item's right-click behavior. Returns true when the item
	 *  consumed the click, so no block interaction or placement runs. */
	private boolean useHeldItem(ClickEvent e) {
		final Material held = getHeldMaterial();
		if (held == null) return false;
		final Material.Behavior b = held.behavior();
		if (b == Material.Behavior.NONE || b == Material.Behavior.PLACE_BLOCK) return false;
		java.util.function.BiPredicate<Material, ClickEvent> hook = itemUseHook;
		return hook != null && hook.test(held, e);
	}

	/** One edit path: server-authoritative in multiplayer, local in singleplayer. */
	private void applyEdit(int x, int y, int z, AbstractBlock block) {
		if (blockEditSink != null && blockEditSink.applyBlockEdit(x, y, z, block)) return;
		Chunk chunk = world.getChunk(x, y, z);
		if (chunk == null) return;
		chunk.setBlock(Math.floorMod(x, Chunk.SIZE), y, Math.floorMod(z, Chunk.SIZE), block);
		renderer.invalidateBlock(x, y, z);
	}

	/** Adapter that lets BlockType behavior hooks read/write this world.
	 *  Single edit path: applyEdit (server-authoritative in multiplayer). */
	private BlockPlacement.BlockEditSink editSink() {
		return new BlockPlacement.BlockEditSink() {
			@Override public long getStateAt(int x, int y, int z) { return VoxelEngine.this.getStateAt(x, y, z); }
			@Override public void setBlock(int x, int y, int z, long state) {
				applyEdit(x, y, z, new AbstractBlock(state));
			}
		};
	}

	/** Packed state at a world cell, AIR when out of range/unloaded. */
	private long getStateAt(int x, int y, int z) {
		if (y < 0 || y >= Chunk.HEIGHT) return BlockState.make(BlockType.AIR.getId());
		final Chunk c = world.getChunk(Math.floorDiv(x, Chunk.SIZE), Math.floorDiv(z, Chunk.SIZE));
		if (c == null) return BlockState.make(BlockType.AIR.getId());
		return c.getState(Math.floorMod(x, Chunk.SIZE), y, Math.floorMod(z, Chunk.SIZE));
	}


	public static VoxelEngine getEngine() {
		return engine;
	}
	public static LightEngine getLightEngine() {
		return lightEngine;
	}


}
