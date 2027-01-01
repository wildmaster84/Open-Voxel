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
import net.openvoxel.engine.world.block.BlockRegistry;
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
import net.openvoxel.engine.world.block.Block;

public class VoxelEngine {
	private static VoxelEngine engine;
	private long window;
	private final int WIDTH = 1280;
	private final int HEIGHT = 720;
	private Renderer renderer;
	private World world;
	private Camera camera;
	private PlayerEntity localPlayer;
	private InputHandler input;
	private PhysicsEngine physics;
	private static LightEngine lightEngine;
	private boolean worldActive = false;

	public interface BlockEditSink {
		boolean applyBlockEdit(int x, int y, int z, AbstractBlock block);
	}
	private BlockEditSink blockEditSink;
	private Runnable worldTickHook;
	private java.util.function.Consumer<Block> pickBlockHook;

	/** Client-side hook for right-clicking a block that has no world-side use
	 *  (a GUI block). Return true to consume the click (no block placement). */
	public interface BlockUseHook {
		boolean use(int x, int y, int z, long state);
	}
	private BlockUseHook blockUseHook;
    private Runnable exitToMenuHandler;
	private Runnable frameHook;

	public void setBlockEditSink(BlockEditSink sink) { this.blockEditSink = sink; }
	public void setPickBlockHook(java.util.function.Consumer<Block> hook) { this.pickBlockHook = hook; }
	public void setBlockUseHook(BlockUseHook hook) { this.blockUseHook = hook; }
    public void setWorldTickHook(Runnable hook) { this.worldTickHook = hook; }

    private Runnable interactHook;
    public void setInteractHook(Runnable hook) { this.interactHook = hook; }
    public void fireInteract() { if (interactHook != null) interactHook.run(); }

    private volatile int lastPoseFlags;
    public int getPoseFlags() { return lastPoseFlags; }
    private volatile Runnable rideDismountHook;
    private boolean prevCrouch;
    public void setRideDismountHook(Runnable hook) { rideDismountHook = hook; }
	public void setExitToMenuHandler(Runnable handler) { this.exitToMenuHandler = handler; }
	public Runnable getExitToMenuHandler() { return exitToMenuHandler; }

	private java.util.function.Consumer<String> chatSendHook;

	public void setChatSendHook(java.util.function.Consumer<String> hook) { this.chatSendHook = hook; }

	private final java.util.Queue<Runnable> mainThreadTasks = new java.util.concurrent.ConcurrentLinkedQueue<>();
	public void runOnMainThread(Runnable r) { mainThreadTasks.offer(r); }

	private Runnable respawnRequestHook;
	public void setRespawnRequestHook(Runnable hook) { this.respawnRequestHook = hook; }

	public void sendChat(String message) {
		if (chatSendHook != null) {
			chatSendHook.accept(message);
		} else {
			ChatHud.addLine("<You> " + message);
		}
	}

    private Runnable shutdownHook;
	private Runnable worldEnterHook;
	public void setWorldEnterHook(Runnable hook) { this.worldEnterHook = hook; }
    public void setShutdownHook(Runnable hook) { this.shutdownHook = hook; }
	public void setFrameHook(Runnable hook) { this.frameHook = hook; }
	private boolean running = true;
	int vsync = 0;
	int renderDistance = 4;
	private String version = "dev";
	private Runnable firstFrameHook;
	private GameEventManager eventManager;

	public VoxelEngine(int vsync, int renderDistance) {
		this.vsync = vsync;
		this.renderDistance = renderDistance;

		if (Settings.get().isAttached()) {
			this.renderDistance = Settings.get().renderDistance;
		}
		engine = this;
	}

	private int serverViewDistanceCap = Integer.MAX_VALUE;
    private int memoryViewDistanceCap=Integer.MAX_VALUE;
    public int getMemoryViewDistanceCap(){return memoryViewDistanceCap;}
    public void setMemoryViewDistanceCap(int cap){
        if(memoryViewDistanceCap==cap)return;
        memoryViewDistanceCap=cap;
        applyRenderDistance();
    }

	public void setServerViewDistanceCap(int cap) {
		this.serverViewDistanceCap = cap;
		applyRenderDistance();
	}

	public int getServerViewDistanceCap() {
		return serverViewDistanceCap;
	}

	public void applyRenderDistance() {
		int effective = effectiveRenderDistance();
		if (camera == null) {
			renderDistance = effective;
		} else {
			camera.setRenderDistance(effective);
		}

		if (renderDistanceListener != null) renderDistanceListener.accept(effective);
	}

	private java.util.function.IntConsumer renderDistanceListener;

	public void setRenderDistanceListener(java.util.function.IntConsumer listener) {
		this.renderDistanceListener = listener;
	}

	private int effectiveRenderDistance() {
		int requested = Settings.get().renderDistance > 0
				? Settings.get().renderDistance : renderDistance;
		return Math.max(2,Math.min(requested,Math.min(serverViewDistanceCap,memoryViewDistanceCap)));
	}

	public void setVersion(String v) { this.version = v; }
	public String getVersion() { return version; }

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

		net.openvoxel.engine.gfx.GfxFactory.create(window);

	}

    public void setVsync(boolean on) {
        this.vsync = on ? 1 : 0;
        net.openvoxel.engine.gfx.GfxFactory.active().setVsync(on);
    }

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
			if (pixels == null) return;
			org.lwjgl.glfw.GLFWImage.Buffer icons = org.lwjgl.glfw.GLFWImage.malloc(1, stack);
			icons.width(w.get(0)).height(h.get(0)).pixels(pixels);
			GLFW.glfwSetWindowIcon(window, icons);
			org.lwjgl.stb.STBImage.stbi_image_free(pixels);
		} catch (Exception e) { System.out.println("[window] icon not set: " + e.getMessage()); }
	}

	private void initBase() {
		eventManager = new GameEventManager();
		UIManager.get().setWindow(window);
		installMenuInput();
	}

	private void installMenuInput() {
		GLFW.glfwSetInputMode(window, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_NORMAL);

		freeCallback(GLFW.glfwSetFramebufferSizeCallback(window, (win, w, h) -> {
		net.openvoxel.engine.gfx.Gfx.get().viewport(0, 0, w, h);
			if (camera != null) camera.setAspect(w, h);
		}));
		freeCallback(GLFW.glfwSetMouseButtonCallback(window, (win, button, action, mods) -> {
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
		GLFW.glfwSetCursorPosCallback(window, null);
		freeCallback(GLFW.glfwSetWindowFocusCallback(window, null));
	}

	public void enterWorld(long seed) {
		exitWorld();
		enterWorld(new World(seed));
	}

	public void enterWorld(World w) {
		exitWorld();
		world = w;
		localPlayer = new PlayerEntity();
		world.addEntity(localPlayer);
		spawnPoint.set(0, 80, 0);
		lightEngine = new LightEngine();
		camera = new Camera(WIDTH, HEIGHT, 95, this.renderDistance, world);
		physics = new PhysicsEngine(world, camera, localPlayer);
		input = new InputHandler(window, camera, physics, this);
		renderer = new Renderer(world, camera);
		worldActive = true;
		if (worldEnterHook != null) worldEnterHook.run();
	}

	public void exitWorld() {
		if (!worldActive) return;
        memoryViewDistanceCap=Integer.MAX_VALUE;
		worldActive = false;
		worldTickHook = null;
		blockEditSink = null;
		pickBlockHook = null;
		blockUseHook = null;
		UIManager.get().closeAll();
		installMenuInput();
		renderer.cleanup();
		renderer = null;
		lightEngine = null;
		input = null;
		physics = null;
		camera = null;
		if (world != null && localPlayer != null) world.removeEntity(localPlayer.entityId);
		localPlayer = null;
		if (world != null) world.close();
		world = null;
	}

	public boolean isWorldActive() { return worldActive; }
	public World getWorld() { return world; }
	public PlayerEntity getLocalPlayer() { return localPlayer; }
	public Camera getCamera() { return camera; }
	public Renderer getRenderer() { return renderer; }
	public PhysicsEngine getPhysics() { return physics; }
	public void stop() { running = false; }

	public static final float WORLD_TICK_RATE = 20.0f;

	private void loop() {
	    final float GAME_TICK_RATE = 60.0f;
	    final float GAME_DT = 1.0f / GAME_TICK_RATE;
	    final int   MAX_GAME_TICKS_PER_FRAME = 5;

	    final float WORLD_DT = 1.0f / WORLD_TICK_RATE;
	    final int   MAX_WORLD_TICKS_PER_FRAME = 2;

	    double lastTime = GLFW.glfwGetTime();
	    float gameAccum  = 0f;
	    float worldAccum = 0f;
	    float renderAccum = 0f;

	    int frames = 0;
	    double lastFpsTime = lastTime;
    final int[] hudW = new int[1], hudH = new int[1];

    net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
    while (!GLFW.glfwWindowShouldClose(window) && running) {
    	long tRender0 = System.nanoTime();
    	boolean drew = gfx.beginFrame();
    	if (drew) {
    		if (worldActive) {
    			renderer.render(input);
    		} else {
    			gfx.setClearColor(0.11f, 0.11f, 0.13f, 1.0f);
    			gfx.clear(true, true);
    				net.openvoxel.engine.audio.SoundEngine.update(null, GAME_DT);
    		}
    	}
        long tRender1 = System.nanoTime();
        if (drew) {
            // One 2D pass for every HUD: setup/restore are re-entrant, so
            // the per-HUD calls nest inside this one and the batch flushes
            // once at the end instead of once per HUD.
            GLFW.glfwGetWindowSize(window, hudW, hudH);
            net.openvoxel.engine.ui.GLUIRenderer.setup2DRendering(
                    hudW[0], hudH[0]);
        StatusHud.render(this);
        ChatHud.render(this);
        UIManager.get().render();
        DebugOverlay.render(this);
            net.openvoxel.engine.ui.GLUIRenderer.restore3DRendering();
        }
    	long tUi = System.nanoTime();
	        
	        double now = GLFW.glfwGetTime();
	        float frameTime = (float) (now - lastTime);
	        lastTime = now;

        if (frameTime > 0.25f) frameTime = 0.25f;
        net.openvoxel.engine.rendering.RenderStats.frameMs = frameTime * 1000f;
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
		                "Open-Voxel Engine - %s",
		                version
		            );
		            GLFW.glfwSetWindowTitle(window, title);
	        	} else {
	        		GLFW.glfwSetWindowTitle(window, "Open-Voxel - " + version);
	        	}
	            frames = 0;
	            lastFpsTime = now;
	        }

	        if (worldActive) input.sampleInput();

	        int gameTicks = 0;
	        while (gameAccum >= GAME_DT && gameTicks < MAX_GAME_TICKS_PER_FRAME) {
        if (worldActive) {
            boolean dead = localPlayer != null && localPlayer.dead;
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
		if (worldActive) {
			world.tick(camera);
			localPlayer.position.set(camera.getPosition());
			localPlayer.yaw = camera.getYaw();
			localPlayer.pitch = camera.getPitch();
			world.tickEntities();
		}
              worldAccum -= WORLD_DT;
	            worldTicks++;
	        }
    	long tTick = System.nanoTime();
        

        if (drew) gfx.endFrame();
        GLFW.glfwPollEvents();
    	long tSwap = System.nanoTime();
    		DebugOverlay.setPhases(
    			(tRender1 - tRender0) / 1_000_000f,
    			(tUi - tRender1) / 1_000_000f,
    			(tTick - tUi) / 1_000_000f,
    			(tSwap - tTick) / 1_000_000f);
        net.openvoxel.engine.rendering.RenderStats.phaseRender = (tRender1 - tRender0) / 1_000_000f;
        net.openvoxel.engine.rendering.RenderStats.phaseUi = (tUi - tRender1) / 1_000_000f;
        net.openvoxel.engine.rendering.RenderStats.phaseTick = (tTick - tUi) / 1_000_000f;
        net.openvoxel.engine.rendering.RenderStats.phaseSwap = (tSwap - tTick) / 1_000_000f;

	        
	    }
	    if (shutdownHook != null) {
	        try { shutdownHook.run(); }
	        catch (Exception e) { System.out.println("[shutdown] hook failed: " + e.getMessage()); e.printStackTrace(); }
	    }
	}

    private final org.joml.Vector3d spawnPoint = new org.joml.Vector3d();

    public void respawnLocalPlayer() {
        if (respawnRequestHook != null) respawnRequestHook.run();
    }

    public void applyServerHealth(float health, boolean dead) {
        if (localPlayer == null) return;
        localPlayer.health = health;
        localPlayer.dead = dead;
    }

    public void applyServerSpawn(double x, double y, double z) {
        applyServerSpawn(x, y, z, true);
    }

    public void applyServerSpawn(double x, double y, double z, boolean isRespawn) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return;
        final double LIMIT = 2_000_000_000.0;
        x = Math.max(-LIMIT, Math.min(LIMIT, x));
        z = Math.max(-LIMIT, Math.min(LIMIT, z));
        y = Math.max(0, Math.min(Chunk.HEIGHT - 1, y));
        if (isRespawn) spawnPoint.set(x, y, z);
        if (localPlayer != null) localPlayer.position.set(x, y, z);
        if (camera != null) camera.setPosition(x, y, z);
        if (physics != null) physics.resetFall();
    }

    public void setSpawnPoint(double x, double y, double z) {
        spawnPoint.set(x, y, z);
    }

	public void cleanup() {
		if (renderer != null) renderer.cleanup();
		net.openvoxel.engine.audio.SoundEngine.destroy();
		GLUIRenderer.disposeFont();
		freeCallback(GLFW.glfwSetFramebufferSizeCallback(window, null));
		freeCallback(GLFW.glfwSetMouseButtonCallback(window, null));
		freeCallback(GLFW.glfwSetKeyCallback(window, null));
		freeCallback(GLFW.glfwSetCharCallback(window, null));
		freeCallback(GLFW.glfwSetScrollCallback(window, null));
		freeCallback(GLFW.glfwSetWindowFocusCallback(window, null));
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

private static final int MIN_BREAKABLE_Y = 1;

	public void registerEvents() {
		eventManager.register(ClickEvent.class, e -> {
			if (!worldActive) return;
			if (localPlayer != null && localPlayer.dead) return;
			if (e.entity) return;

			if (e.type == ClickEvent.ClickType.RIGHT && useHeldItem(e)) return;

			final int x = e.worldX, y = e.worldY, z = e.worldZ;
			if (!e.onBlock) return;
			if (y < 0 || y >= Chunk.HEIGHT) return;

			switch (e.type) {
				case LEFT: {
					if (y >= MIN_BREAKABLE_Y) {
						final long broken = getStateAt(x, y, z);
						applyEdit(x, y, z, new AbstractBlock(BlockRegistry.AIR));
						final Block bt = BlockRegistry.byId(BlockState.typeId(broken));
						bt.onBroken(editSink(), x, y, z, broken);
					}
					return;
				}
				case MIDDLE: {
					Block picked = camera.pickBlock();
					if (picked != null && pickBlockHook != null) pickBlockHook.accept(picked);
					return;
				}
				case RIGHT: {
				final Hit h = camera.getInputHandler().pickBlockFromCamera();
				final long clickedState = h != null ? getStateAt(h.x, h.y, h.z)
						: BlockRegistry.AIR_STATE;
				if (h != null) {
					final Block clickedType = BlockRegistry.byId(BlockState.typeId(clickedState));
					if (clickedType.onUse(editSink(), h.x, h.y, h.z, clickedState)) return;
					if (blockUseHook != null
							&& blockUseHook.use(h.x, h.y, h.z, clickedState)) return;
				}

					final AbstractBlock inHand = camera.getBlockInHand();
				final Block t = inHand.getBlock();
				if (t == null || t == BlockRegistry.AIR) return;
				if (h == null) return;

				final PlacementContext ctx = new PlacementContext(
						h.nx, h.ny, h.nz, h.fx, h.fy, h.fz,
						camera.getFacingReversed().ordinal());

				final long clickedMerged = t.placeIntoExisting(editSink(), h.x, h.y, h.z, clickedState, ctx);
				if (clickedMerged != -1L) {
					applyEdit(h.x, h.y, h.z, new AbstractBlock(clickedMerged));
					return;
				}
					final int px = h.x + h.nx, py = h.y + h.ny, pz = h.z + h.nz;
					if (py < 0 || py >= Chunk.HEIGHT) return;
					final long target = getStateAt(px, py, pz);
					final Block tt = BlockRegistry.byId(BlockState.typeId(target));
					if (tt != BlockRegistry.AIR) {
						final long merged = t.placeIntoExisting(editSink(), px, py, pz, target, ctx);
						if (merged != -1L) {
							applyEdit(px, py, pz, new AbstractBlock(merged));
							return;
						}
						if (!BlockPlacement.canReplaceInto(t, tt, target)) return;
					}
					if (BlockPlacement.cellBlocked(editSink(), px, py, pz)) return;
					final long placed = t.computePlacementState(ctx, BlockState.make(t.getId()));
					if (camera.getInputHandler().intersectsPlayer(px, py, pz, placed)) return;

					if (!t.canPlaceAt(editSink(), px, py, pz)) return;
					if (!BlockPlacement.footingOk(t, editSink(), px, py, pz)) return;

					applyEdit(px, py, pz, new AbstractBlock(placed));
					t.onPlaced(editSink(), px, py, pz, placed);
					return;
				}
			}
		});
	}

	public volatile java.util.function.BiPredicate<Material, ClickEvent> itemUseHook;
	public volatile java.util.function.Supplier<Material> heldMaterialProvider;

	public Material getHeldMaterial() {
		java.util.function.Supplier<Material> p = heldMaterialProvider;
		if (p != null) {
			Material m = p.get();
			if (m != null) return m;
		}
		final AbstractBlock inHand = camera.getBlockInHand();
		final Block t = inHand != null ? inHand.getBlock() : null;
		if (t == null || t == BlockRegistry.AIR) return null;
		return Material.registerBlockItem(t);
	}

	private boolean useHeldItem(ClickEvent e) {
		final Material held = getHeldMaterial();
		if (held == null) return false;
		final Material.Behavior b = held.behavior();
		if (b == Material.Behavior.NONE || b == Material.Behavior.PLACE_BLOCK) return false;
		java.util.function.BiPredicate<Material, ClickEvent> hook = itemUseHook;
		return hook != null && hook.test(held, e);
	}

	private void applyEdit(int x, int y, int z, AbstractBlock block) {
		if (blockEditSink != null && blockEditSink.applyBlockEdit(x, y, z, block)) return;
		Chunk chunk = world.getChunk(x, y, z);
		if (chunk == null) return;
		chunk.setBlock(Math.floorMod(x, Chunk.SIZE), y, Math.floorMod(z, Chunk.SIZE), block);
		renderer.invalidateBlock(x, y, z);
	}

	private BlockPlacement.BlockEditSink editSink() {
		return new BlockPlacement.BlockEditSink() {
			@Override public long getStateAt(int x, int y, int z) { return VoxelEngine.this.getStateAt(x, y, z); }
			@Override public void setBlock(int x, int y, int z, long state) {
				applyEdit(x, y, z, new AbstractBlock(state));
			}
		};
	}

	private long getStateAt(int x, int y, int z) {
		if (y < 0 || y >= Chunk.HEIGHT) return BlockRegistry.AIR_STATE;
		final Chunk c = world.getChunk(Math.floorDiv(x, Chunk.SIZE), Math.floorDiv(z, Chunk.SIZE));
		if (c == null) return BlockRegistry.AIR_STATE;
		return c.getState(Math.floorMod(x, Chunk.SIZE), y, Math.floorMod(z, Chunk.SIZE));
	}


	public static VoxelEngine getEngine() {
		return engine;
	}
	public static LightEngine getLightEngine() {
		return lightEngine;
	}


}
