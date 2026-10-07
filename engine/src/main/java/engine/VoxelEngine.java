package engine;

import engine.net.Protocol;
import engine.character.PlayerRenderer;
import engine.ui.ChatHud;

import engine.rendering.Renderer;
import engine.ui.StatusHud;
import engine.ui.UIManager;
import engine.ui.DebugOverlay;
import engine.world.AbstractBlock;
import engine.world.Chunk;
import engine.world.World;
import engine.world.block.BlockState;
import engine.world.block.BlockShape;
import engine.world.block.BlockType;
import engine.world.block.LiquidProperties;
import engine.world.block.BlockPlacement;
import engine.world.block.BlockPlacement.PlacementContext;
import engine.events.GameEventManager;
import engine.events.player.ClickEvent;
import engine.input.InputHandler;
import engine.input.InputHandler.Hit;
import engine.light.LightEngine;
import engine.physics.PhysicsEngine;
import engine.rendering.Camera;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

public class VoxelEngine {
	private static VoxelEngine engine;
	private long window;
	private final int WIDTH = 1280;
	private final int HEIGHT = 720;
	// World-side systems: null while in menu mode (see enterWorld/exitWorld).
	private Renderer renderer;
	private World world;
	private Camera camera;
	private engine.entity.PlayerEntity localPlayer;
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

    /** Fired on any in-world left/right click (attack/use) — client sends the
     *  interact swing to the server from this hook. */
    private Runnable interactHook;
    public void setInteractHook(Runnable hook) { this.interactHook = hook; }
    public void fireInteract() { if (interactHook != null) interactHook.run(); }

    /** Latest pose flag byte (Protocol.POSE_*), refreshed per game tick. */
    private volatile int lastPoseFlags;
    public int getPoseFlags() { return lastPoseFlags; }
	public void setExitToMenuHandler(Runnable handler) { this.exitToMenuHandler = handler; }
	public Runnable getExitToMenuHandler() { return exitToMenuHandler; }

	/** Chat send hook — the client installs this to route submissions to the
	 *  server (or the integrated singleplayer loopback). Null in pure
	 *  singleplayer-less engine use; chat then just echoes locally. */
	private java.util.function.Consumer<String> chatSendHook;

	public void setChatSendHook(java.util.function.Consumer<String> hook) { this.chatSendHook = hook; }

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
     *  save the singleplayer world Ã¢â‚¬â€ quit paths that skip exitToMenuHandler
     *  (window close) would otherwise lose unsaved chunks. */
    private Runnable shutdownHook;
    public void setShutdownHook(Runnable hook) { this.shutdownHook = hook; }
	public void setFrameHook(Runnable hook) { this.frameHook = hook; }
	private boolean running = true;
	int vsync = 0;
	int renderDistance = 4;
	private String version = "dev";
	/** Run once after init, before the first frame Ã¢â‚¬â€ window and GL are up. */
	private Runnable firstFrameHook;
	private GameEventManager eventManager;

	public VoxelEngine(int vsync, int renderDistance) {
		this.vsync = vsync;
		this.renderDistance = renderDistance;
		engine = this;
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
		window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "Open-Voxel Engine", MemoryUtil.NULL, MemoryUtil.NULL);
		if (window == MemoryUtil.NULL) {
			throw new RuntimeException("Failed to create GLFW window");
		}
		setWindowIcon();
		GLFW.glfwMakeContextCurrent(window);
		GL.createCapabilities();
		GLFW.glfwSwapInterval(this.vsync);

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
			// NB: stack-allocated Ã¢â‚¬â€ do NOT close/free this buffer (heap corruption).
			org.lwjgl.glfw.GLFWImage.Buffer icons = org.lwjgl.glfw.GLFWImage.malloc(1, stack);
			icons.width(w.get(0)).height(h.get(0)).pixels(pixels);
			GLFW.glfwSetWindowIcon(window, icons);
			org.lwjgl.stb.STBImage.stbi_image_free(pixels);
		} catch (Exception ignored) {}
	}

	/** Window + UI only ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Â no world. The game opens its menu screens now. */
	private void initBase() {
		eventManager = new GameEventManager();
		UIManager.get().setWindow(window);
		installMenuInput();
	}

	/**
	 * Menu-mode input routing. In-game input lives in InputHandler (created in
	 * enterWorld, which POLLS keys/buttons rather than registering callbacks,
	 * so these stay installed) ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Â gate on !worldActive so a press is never
	 * handled twice (once here, once by the in-game poll).
	 */
	private void installMenuInput() {
		GLFW.glfwSetInputMode(window, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_NORMAL);
		// Resize handling lives here (process lifetime), not in InputHandler ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Â
		// InputHandler only exists while a world is active, so in menu mode the
		// viewport never tracked the window and layouts broke on resize.
		GLFW.glfwSetFramebufferSizeCallback(window, (win, w, h) -> {
			GL11.glViewport(0, 0, w, h);
			if (camera != null) camera.setAspect(w, h);
		});
		GLFW.glfwSetMouseButtonCallback(window, (win, button, action, mods) -> {
			// GUI clicks route here in both modes ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Â the in-game poll only
			// handles block clicks when NO GUI is open, so nothing is double-fired.
			if (action == GLFW.GLFW_PRESS && UIManager.get().hasActiveGUIs()) {
				double[] cx = new double[1], cy = new double[1];
				GLFW.glfwGetCursorPos(window, cx, cy);
				UIManager.get().onMouseClick((int) cx[0], (int) cy[0], button);
			}
		});
		GLFW.glfwSetKeyCallback(window, (win, key, scancode, action, mods) -> {
			if (action == GLFW.GLFW_PRESS && UIManager.get().hasActiveGUIs()) {
				UIManager.get().onKeyPress(key);
			}
		});
		GLFW.glfwSetCharCallback(window, (win, codepoint) -> {
			if (UIManager.get().hasActiveGUIs()) {
				UIManager.get().onCharTyped(codepoint);
			}
		});
		GLFW.glfwSetCursorPosCallback(window, null); // no mouse-look in menu mode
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
		localPlayer = new engine.entity.PlayerEntity();
		world.addEntity(localPlayer);
		// Reset per-world health state; spawn point is set by the caller
		// (singleplayer: server welcome; menus: default origin).
		damageAccum = 0f;
		sinceDamage = 999f;
		spawnPoint.set(0, 80, 0);
		lightEngine = new LightEngine();
		camera = new Camera(WIDTH, HEIGHT, 95, this.renderDistance, world);
		physics = new PhysicsEngine(world, camera);
		input = new InputHandler(window, camera, physics, this);
		renderer = new Renderer(world, camera);
		worldActive = true;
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
		world = null;
	}

	public boolean isWorldActive() { return worldActive; }
	public World getWorld() { return world; }
	/** The local player as an entity (position synced from the camera each frame). */
	public engine.entity.PlayerEntity getLocalPlayer() { return localPlayer; }
	public Camera getCamera() { return camera; }
	public Renderer getRenderer() { return renderer; }
	public engine.physics.PhysicsEngine getPhysics() { return physics; }
	public void stop() { running = false; }

	private void loop() {
	    final float GAME_TICK_RATE = 60.0f;
	    final float GAME_DT = 1.0f / GAME_TICK_RATE;
	    final int   MAX_GAME_TICKS_PER_FRAME = 5;

	    final float WORLD_TICK_RATE = 20.0f;
	    final float WORLD_DT = 1.0f / WORLD_TICK_RATE;
	    final int   MAX_WORLD_TICKS_PER_FRAME = 2;

	    double lastTime = GLFW.glfwGetTime();
	    float gameAccum  = 0f;
	    float worldAccum = 0f;
	    float renderAccum = 0f;

	    int frames = 0;
	    double lastFpsTime = lastTime;

    while (!GLFW.glfwWindowShouldClose(window) && running) {
    	long tRender0 = System.nanoTime();
    	if (worldActive) {
    		renderer.render(input);
    	} else {
    		// Menu mode: flat backdrop, screens draw on top.
    		GL11.glClearColor(0.11f, 0.11f, 0.13f, 1.0f);
    		GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
    	}
        long tRender1 = System.nanoTime();
        StatusHud.render(this);
        ChatHud.render(this);
        UIManager.get().render();
        DebugOverlay.render(this);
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
		            Vector3f pos = camera.getPosition();
		            String title = String.format(
		                "Open-Voxel Engine - %s | FPS: %d | Pos: (%d, %d, %d) | Chunks: %s | Facing: %s",
		                version, frames,
		                (int) pos.x, (int) pos.y, (int) pos.z,
		                world.getChunks().entrySet().size(),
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
            if (!dead) {
                input.applyMovement(GAME_DT);
                physics.tick(GAME_DT, input.isJumpPressed(), input.isCrouchPressed());
            }
            // Body pose for the player model (third person + network flags):
            // crouch wins over airborne over sprint, else the walk cycle.
            int poseFlags = dead ? 0
                    : (input.isCrouchPressed() ? Protocol.POSE_CROUCH : 0)
                    | (!physics.isOnGround() ? Protocol.POSE_AIRBORNE : 0)
                    | (input.isSprintPressed() ? Protocol.POSE_SPRINT : 0);
            lastPoseFlags = poseFlags;
            if (renderer != null) renderer.setLocalPose(
                    (poseFlags & Protocol.POSE_CROUCH) != 0 ? PlayerRenderer.POSE_CROUCH
                    : (poseFlags & Protocol.POSE_AIRBORNE) != 0 ? PlayerRenderer.POSE_AIRBORNE
                    : (poseFlags & Protocol.POSE_SPRINT) != 0 ? PlayerRenderer.POSE_RUN
                    : PlayerRenderer.POSE_NORMAL);
            tickHealth(GAME_DT);
	            renderer.tick(GAME_DT);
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
        

        GLFW.glfwSwapBuffers(window);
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
	        catch (Exception e) { System.out.println("[shutdown] hook failed: " + e.getMessage()); }
	    }
	}

    // ------------------------------------------------------------------
    // Health: liquid damage, regen, death + respawn.
    // ------------------------------------------------------------------
    /** Damage accumulator (float damage per tick applied to int-ish health). */
    private float damageAccum;
    /** Seconds since the last damage Ã¢â‚¬â€ regen kicks in after a grace period. */
    private float sinceDamage = 999f;
    /** Respawn point (set on world enter / server welcome). */
    private final org.joml.Vector3f spawnPoint = new org.joml.Vector3f();

    private void tickHealth(float dt) {
        if (localPlayer == null || localPlayer.dead) return;

        // Liquid damage: per-liquid damagePerTick at 20 Hz (world-tick
        // semantics), scaled to the 60 Hz game tick.
        BlockType liquid = physics.getSubmergedLiquid();
        if (liquid != null) {
            float dmg = LiquidProperties.of(liquid.getId()).damagePerTick;
            if (dmg > 0f) {
                damageAccum += dmg * (dt / 0.05f); // per world tick (0.05 s)
                sinceDamage = 0f;
                int whole = (int) damageAccum;
                if (whole > 0) {
                    damageAccum -= whole;
                    localPlayer.health = Math.max(0f, localPlayer.health - whole);
                }
            }
        }

        if (localPlayer.health <= 0f) {
            localPlayer.dead = true;
            return;
        }

        // Regen: 1 HP every 2.5 s after 5 s without damage.
        sinceDamage += dt;
        if (sinceDamage > 5f) {
            damageAccum += dt / 2.5f;
            int whole = (int) damageAccum;
            if (whole > 0) {
                damageAccum -= whole;
                localPlayer.health = Math.min(localPlayer.maxHealth, localPlayer.health + whole);
            }
        }
    }

    /** Respawns the local player at the spawn point (R key on the death screen). */
    public void respawnLocalPlayer() {
        if (localPlayer == null) return;
        localPlayer.health = localPlayer.maxHealth;
        localPlayer.dead = false;
        damageAccum = 0f;
        sinceDamage = 999f;
        camera.setPosition(spawnPoint);
    }

    /** Records the respawn point (server welcome / world enter). */
    public void setSpawnPoint(float x, float y, float z) {
        spawnPoint.set(x, y, z);
    }

	public void cleanup() {
		if (renderer != null) renderer.cleanup();
		GLFW.glfwDestroyWindow(window);
		GLFW.glfwTerminate();
		GLFW.glfwSetErrorCallback(null).free();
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
			final int x = e.worldX, y = e.worldY, z = e.worldZ;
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
					// face â€” only when that cell accepts it.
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
