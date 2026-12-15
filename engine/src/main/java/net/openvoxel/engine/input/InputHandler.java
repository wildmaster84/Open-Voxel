package net.openvoxel.engine.input;

import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.ui.PauseMenu;
import net.openvoxel.engine.ui.UIManager;
import net.openvoxel.engine.world.AbstractBlock;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;
import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.events.player.ClickEvent;
import net.openvoxel.engine.events.player.ClickEvent.ClickType;
import net.openvoxel.engine.gui.PlayerInventory;
import net.openvoxel.engine.physics.PhysicsEngine;
import net.openvoxel.engine.physics.PhysicsEngine.AABB;

import org.lwjgl.glfw.GLFW;
import org.joml.Vector3f;

public class InputHandler {
    private long window;
    private Camera camera;
    private PhysicsEngine physics;
    private double lastMouseX, lastMouseY;
    private boolean firstMouse = true;
    /** Cursor mode seen by the last cursor event; any transition
     *  (menu open/close, focus loss/regain) invalidates the baseline. */
    private int lastCursorMode = -1;

    private static final double CLICK_COOLDOWN_SEC = 0.05;
    private static final float PICK_MAX_DIST = 6.0f;

    private double lastLeftClickTime = 0.0;
    private double lastMiddleClickTime = 0.0;
    private double lastRightClickTime = 0.0;
    private double escPressTime = 0.0;   // per-key cooldowns: ESC and E must
    private double ePressTime = 0.0;     // not share one rate limiter
    private double iPressTime = 0.0;
    private boolean iWasDown = false;
    /** Client-set factory for the I-key menu (builder-designed screens live
     *  in the client module; the engine can't reference them directly). */
    private java.util.function.Supplier<net.openvoxel.engine.gui.GUI> customInventory;

    /** Rebindable action key (Settings-owned; movement stays fixed). */
    private static int key(String action) {
        return net.openvoxel.engine.Settings.get().bind(action);
    }

    public void setCustomInventory(java.util.function.Supplier<net.openvoxel.engine.gui.GUI> factory) {
        this.customInventory = factory;
    }

    private static final float PLAYER_WIDTH = net.openvoxel.engine.physics.PlayerDimensions.WIDTH;
    private static final float PLAYER_DEPTH = net.openvoxel.engine.physics.PlayerDimensions.DEPTH;
    private static final float PLAYER_HEIGHT = net.openvoxel.engine.physics.PlayerDimensions.HEIGHT;
    private static final float EYE_HEIGHT = net.openvoxel.engine.physics.PlayerDimensions.EYE_HEIGHT;
    private static final float RAY_EPS = 1e-4f;
    /** Doors pick as their full cell (both halves) so a click anywhere on
     *  the door block toggles/breaks it — physics collision stays the thin
     *  panel via BlockShape.collisionBoxes. */
    private static final java.util.List<AABB> FULL_CELL_PICK =
        java.util.List.of(new AABB(0f, 0f, 0f, 1f, 1f, 1f));

    private boolean leftWasDown = false;
    private boolean middleWasDown = false;
    private boolean rightWasDown = false;
    private boolean escWasDown = false;
    private boolean eWasDown = false;
    private boolean rWasDown = false;
    private boolean f3WasDown = false;
    private boolean f6WasDown = false;
    private boolean f5WasDown = false;
    private boolean bWasDown = false;
    private boolean lWasDown = false;
    private boolean kWasDown = false;
    private boolean tWasDown = false;

    private Hit hoverHit;
    private VoxelEngine voxelEngine;

    private boolean wPressed, sPressed, aPressed, dPressed;
    private boolean sprintPressed, crouchPressed;
    public boolean paused = false;

    PauseMenu pauseMenu;
    PlayerInventory inventoryMenu;

    /** Fired on each in-world mouse wheel notch (+1 = next slot,
     *  -1 = previous). The client wires this to the hotbar wheel
     *  selection (SLOT_CLICK / CLICK_HOTBAR). */
    public static volatile java.util.function.IntConsumer hotbarScrollHook;

    public InputHandler(long window, Camera camera, PhysicsEngine physics, VoxelEngine voxelEngine) {
        this.voxelEngine = voxelEngine;
        this.window = window;
        this.camera = camera;
        this.physics = physics;
        camera.setInput(this);

        GLFW.glfwSetInputMode(window, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_DISABLED);
        // Raw mouse motion: while captured, GLFW reports raw device deltas
        // instead of clamped screen positions — immune to cursor teleports
        // (mode switches, focus, clip-snaps) and to window-edge clamping.
        // Only takes effect while the cursor is disabled; harmless in menus.
        if (GLFW.glfwRawMouseMotionSupported()) {
            GLFW.glfwSetInputMode(window, GLFW.GLFW_RAW_MOUSE_MOTION, GLFW.GLFW_TRUE);
        }
        // Key callback: in-world PRESS edges go to active GUIs only. Key
        // binds are the game's own business — there is no plugin keybind
        // relay (the old v13 KEY_PRESS path was removed).
        GLFW.glfwSetKeyCallback(window, (win, key, scancode, action, mods) -> {
            // Preserve the engine's GUI key routing (chat, text fields) --
            // GLFW allows ONE key callback per window; this replaces the
            // one VoxelEngine installed, so it must forward the same events.
            if (action == GLFW.GLFW_PRESS && UIManager.get().hasActiveGUIs()) {
                UIManager.get().onKeyPress(key);
            }
            if (action != GLFW.GLFW_PRESS) return;
            if (UIManager.get().hasActiveGUIs()) return;
        });
        // Wheel: GUIs get scroll events (preserving VoxelEngine's menu-mode
        // routing -- GLFW allows ONE scroll callback per window, so this
        // replaces the one VoxelEngine installed and must forward to it);
        // in-world notches drive the hotbar selection.
        GLFW.glfwSetScrollCallback(window, (win, dx, dy) -> {
            if (UIManager.get().hasActiveGUIs()) {
                double[] cx = new double[1], cy = new double[1];
                GLFW.glfwGetCursorPos(window, cx, cy);
                UIManager.get().onScroll((int) cx[0], (int) cy[0], dy);
                return;
            }
            java.util.function.IntConsumer hook = hotbarScrollHook;
            if (hook != null && dy != 0) hook.accept(dy > 0 ? -1 : 1);
        });
        // Tab out / tab back in: the cursor position jumps while we're not
        // looking (OS shows it, user moves it, refocus recaptures it). The
        // first cursor event after any focus change must re-baseline instead
        // of computing a delta from the pre-tab position — that delta was
        // the "viewport snaps after alt-tab" bug.
        GLFW.glfwSetWindowFocusCallback(window, (win, focused) -> {
            firstMouse = true;
        });
        GLFW.glfwSetCursorPosCallback(window, (win, xpos, ypos) -> {
            // Any cursor-mode transition (menu open/close, tab out/back)
            // invalidates the position baseline: the first event after a
            // transition re-baselines instead of feeding a teleport-sized
            // delta into the camera.
            int cursorMode = GLFW.glfwGetInputMode(window, GLFW.GLFW_CURSOR);
            if (firstMouse || cursorMode != lastCursorMode) {
                lastMouseX = xpos;
                lastMouseY = ypos;
                firstMouse = false;
                lastCursorMode = cursorMode;
                return;
            }

            // Visible cursor (menu/GUI): no look input at all.
            if (cursorMode != GLFW.GLFW_CURSOR_DISABLED) return;
            if (paused) return;
            if (GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_FOCUSED) == GLFW.GLFW_FALSE) {
                firstMouse = true; // re-baseline on refocus
                return;
            }

            double xoffset = xpos - lastMouseX;
            double yoffset = ypos - lastMouseY;
            lastMouseX = xpos;
            lastMouseY = ypos;

            float sensitivity = 0.1f;
            camera.setYaw(camera.getYaw() + (float) xoffset * sensitivity);
            camera.setPitch(camera.getPitch() + (float) yoffset * sensitivity);
            if (camera.getPitch() > 89.0f) camera.setPitch(89.0f);
            if (camera.getPitch() < -89.0f) camera.setPitch(-89.0f);
        });

        pauseMenu = new PauseMenu(camera, camera.getAspect()[0], camera.getAspect()[1]);
        inventoryMenu = new PlayerInventory(camera);
    }

    private boolean aabbIntersects(double minAx, double minAy, double minAz, double maxAx, double maxAy, double maxAz,
                                   double minBx, double minBy, double minBz, double maxBx, double maxBy, double maxBz) {
        return (minAx < maxBx && maxAx > minBx)
            && (minAy < maxBy && maxAy > minBy)
            && (minAz < maxBz && maxAz > minBz);
    }

    /** Placement guard: would this cell overlap the player's AABB? Public —
     *  the engine's right-click handler enforces it at placement time. */
    public boolean intersectsPlayer(int bx, int by, int bz) {
        double bMinX = bx, bMinY = by, bMinZ = bz;
        double bMaxX = bx + 1, bMaxY = by + 1, bMaxZ = bz + 1;
        org.joml.Vector3d p = camera.getPosition();
        double halfW = PLAYER_WIDTH * 0.5f;
        double halfD = PLAYER_DEPTH * 0.5f;
        double pMinX = p.x - halfW, pMaxX = p.x + halfW;
        double pMinZ = p.z - halfD, pMaxZ = p.z + halfD;
        // Crouch-aware: use the height physics actually gives the player,
        // so crouching under a gap allows placement.
        float height = crouchPressed
                ? net.openvoxel.engine.physics.PlayerDimensions.CROUCH_HEIGHT : PLAYER_HEIGHT;
        double pMinY = p.y, pMaxY = p.y + height;
        return aabbIntersects(pMinX, pMinY, pMinZ, pMaxX, pMaxY, pMaxZ, bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ);
    }

    private static long getStateAt(World world, int x, int y, int z) {
        if (y < 0 || y >= Chunk.HEIGHT) return BlockState.make(BlockType.AIR.getId());
        // getChunk would synchronously load/generate on the render thread
        // (per-frame hover raycast); getState returns AIR for missing chunks.
        return world.getState(x, y, z);
    }

    private boolean isAir(int x, int y, int z) {
        long state = getStateAt(camera.getWorld(), x, y, z);
        return !BlockType.fromId(BlockState.typeId(state)).isSolid();
    }
    
    private boolean isSlab(int x, int y, int z) {
        long state = getStateAt(camera.getWorld(), x, y, z);
        // Read the two bits directly — no allocation per hover check.
        return BlockType.fromId(BlockState.typeId(state)) == BlockType.SLAB
                && BlockState.slabKind(state) != BlockState.SLAB_KIND_DOUBLE;
    }

    public static final class Hit {
        public final int x, y, z;
        public final int nx, ny, nz;
        /** Hit position within the block, [0..1]. Needed for half-click placement. */
        public final float fx, fy, fz;

        Hit(int x, int y, int z, int nx, int ny, int nz, float fx, float fy, float fz) {
            this.x = x; this.y = y; this.z = z;
            this.nx = nx; this.ny = ny; this.nz = nz;
            this.fx = fx; this.fy = fy; this.fz = fz;
        }
    }

    public Hit getHoverHit() { return hoverHit; }

    /** Local arm swing + network relay hook for left/right clicks. */
    private void swingInteract() {
        net.openvoxel.engine.rendering.Renderer r = voxelEngine.getRenderer();
        if (r != null) r.getPlayerRenderer().triggerSwing();
        voxelEngine.fireInteract();
    }

    public Hit pickBlockFromCamera() {
        org.joml.Vector3d eye = new org.joml.Vector3d(camera.getPosition()).add(0.0, EYE_HEIGHT, 0.0);

        float yawRad   = (float) Math.toRadians(camera.getYaw());
        float pitchRad = (float) Math.toRadians(camera.getPitch());
        float cosP = (float) Math.cos(pitchRad);
        float sinP = (float) Math.sin(pitchRad);
        float sinY = (float) Math.sin(yawRad);
        float cosY = (float) Math.cos(yawRad);

        org.joml.Vector3d dir = new org.joml.Vector3d(sinY * cosP, -sinP, -cosY * cosP);
        if (dir.lengthSquared() < 1e-6f) return null;

        int vx = (int) Math.floor(eye.x);
        int vy = (int) Math.floor(eye.y);
        int vz = (int) Math.floor(eye.z);

        int stepX = dir.x > 0 ? 1 : (dir.x < 0 ? -1 : 0);
        int stepY = dir.y > 0 ? 1 : (dir.y < 0 ? -1 : 0);
        int stepZ = dir.z > 0 ? 1 : (dir.z < 0 ? -1 : 0);

        final double invDx = dir.x != 0 ? 1.0 / Math.abs(dir.x) : Double.POSITIVE_INFINITY;
        final double invDy = dir.y != 0 ? 1.0 / Math.abs(dir.y) : Double.POSITIVE_INFINITY;
        final double invDz = dir.z != 0 ? 1.0 / Math.abs(dir.z) : Double.POSITIVE_INFINITY;

        double tMaxX, tMaxY, tMaxZ;
        if (stepX > 0)      tMaxX = ((vx + 1) - eye.x) * invDx;
        else if (stepX < 0) tMaxX = (eye.x - vx) * invDx;
        else                tMaxX = Double.POSITIVE_INFINITY;

        if (stepY > 0)      tMaxY = ((vy + 1) - eye.y) * invDy;
        else if (stepY < 0) tMaxY = (eye.y - vy) * invDy;
        else                tMaxY = Double.POSITIVE_INFINITY;

        if (stepZ > 0)      tMaxZ = ((vz + 1) - eye.z) * invDz;
        else if (stepZ < 0) tMaxZ = (eye.z - vz) * invDz;
        else                tMaxZ = Double.POSITIVE_INFINITY;

        double tDeltaX = stepX != 0 ? invDx : Double.POSITIVE_INFINITY;
        double tDeltaY = stepY != 0 ? invDy : Double.POSITIVE_INFINITY;
        double tDeltaZ = stepZ != 0 ? invDz : Double.POSITIVE_INFINITY;

        if (tMaxX < Double.POSITIVE_INFINITY) tMaxX += RAY_EPS;
        if (tMaxY < Double.POSITIVE_INFINITY) tMaxY += RAY_EPS;
        if (tMaxZ < Double.POSITIVE_INFINITY) tMaxZ += RAY_EPS;

        World w = camera.getWorld();

        double bestT = Double.POSITIVE_INFINITY;
        Hit bestHit = null;
        double t = 0;

        while (t <= PICK_MAX_DIST) {
            int nx = 0, ny = 0, nz = 0;

            // Standard DDA step
            if (tMaxX < tMaxY) {
                if (tMaxX < tMaxZ) {
                    vx += stepX;
                    t = tMaxX;
                    tMaxX += tDeltaX;
                    nx = -stepX;
                } else {
                    vz += stepZ;
                    t = tMaxZ;
                    tMaxZ += tDeltaZ;
                    nz = -stepZ;
                }
            } else {
                if (tMaxY < tMaxZ) {
                    vy += stepY;
                    t = tMaxY;
                    tMaxY += tDeltaY;
                    ny = -stepY;
                } else {
                    vz += stepZ;
                    t = tMaxZ;
                    tMaxZ += tDeltaZ;
                    nz = -stepZ;
                }
            }
            if (t > PICK_MAX_DIST) break;

            long state = getStateAt(w, vx, vy, vz);
            if (BlockState.typeId(state) == BlockType.AIR.getId()) continue;

            BlockType type = BlockType.fromId(BlockState.typeId(state));
            // Liquids aren't pickable, but non-solid blocks (torch/flower/grass)
            // still need a hitbox so they can be targeted and broken.
            if (type.isLiquid()) continue;

            java.util.List<AABB> localBoxes =
                (type.getShape() == net.openvoxel.engine.world.block.BlockShape.STAIRS)
                    ? net.openvoxel.engine.world.block.StairCorners.collisionBoxes(w, vx, vy, vz, state)
                    : (type == BlockType.DOOR || type == BlockType.DOOR_UPPER)
                    ? FULL_CELL_PICK
                    : type.getShape().collisionBoxes(state);
            for (AABB localBox : localBoxes) {
                // convert local [0..1] box to world coordinates
                double minX = vx + localBox.minX;
                double minY = vy + localBox.minY;
                double minZ = vz + localBox.minZ;
                double maxX = vx + localBox.maxX;
                double maxY = vy + localBox.maxY;
                double maxZ = vz + localBox.maxZ;

                int[] nOut = new int[3];
                double tHit = rayIntersectAABB(eye, dir,
                        minX, minY, minZ,
                        maxX, maxY, maxZ,
                        nOut);

                if (tHit >= 0 && tHit <= PICK_MAX_DIST && tHit < bestT) {
                    bestT = tHit;
                    double hx = eye.x + dir.x * tHit - vx;
                    double hy = eye.y + dir.y * tHit - vy;
                    double hz = eye.z + dir.z * tHit - vz;
                    bestHit = new Hit(vx, vy, vz, nOut[0], nOut[1], nOut[2],
                            (float) Math.max(0, Math.min(1, hx)),
                            (float) Math.max(0, Math.min(1, hy)),
                            (float) Math.max(0, Math.min(1, hz)));
                }
            }
        }

        return bestHit;
    }

    
 // returns entry t or +INF if no hit; outNormal[0..2] = face normal
    private double rayIntersectAABB(org.joml.Vector3d origin, org.joml.Vector3d dir,
                                    double minX, double minY, double minZ,
                                    double maxX, double maxY, double maxZ,
                                    int[] outNormal) {
        double tmin = 0;
        double tmax = PICK_MAX_DIST;

        int hitAxis = -1;
        int hitSign = 0;

        // X
        if (Math.abs(dir.x) < 1e-6f) {
            if (origin.x < minX || origin.x > maxX) return Double.POSITIVE_INFINITY;
        } else {
            double inv = 1.0 / dir.x;
            double t1 = (minX - origin.x) * inv;
            double t2 = (maxX - origin.x) * inv;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            if (t1 > tmin) {
                tmin = t1;
                hitAxis = 0;
                hitSign = dir.x > 0 ? -1 : 1;
            }
            tmax = Math.min(tmax, t2);
            if (tmin > tmax) return Double.POSITIVE_INFINITY;
        }

        // Y
        if (Math.abs(dir.y) < 1e-6f) {
            if (origin.y < minY || origin.y > maxY) return Double.POSITIVE_INFINITY;
        } else {
            double inv = 1.0 / dir.y;
            double t1 = (minY - origin.y) * inv;
            double t2 = (maxY - origin.y) * inv;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            if (t1 > tmin) {
                tmin = t1;
                hitAxis = 1;
                hitSign = dir.y > 0 ? -1 : 1;
            }
            tmax = Math.min(tmax, t2);
            if (tmin > tmax) return Double.POSITIVE_INFINITY;
        }

        // Z
        if (Math.abs(dir.z) < 1e-6f) {
            if (origin.z < minZ || origin.z > maxZ) return Double.POSITIVE_INFINITY;
        } else {
            double inv = 1.0 / dir.z;
            double t1 = (minZ - origin.z) * inv;
            double t2 = (maxZ - origin.z) * inv;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            if (t1 > tmin) {
                tmin = t1;
                hitAxis = 2;
                hitSign = dir.z > 0 ? -1 : 1;
            }
            tmax = Math.min(tmax, t2);
            if (tmin > tmax) return Double.POSITIVE_INFINITY;
        }

        if (hitAxis == -1) return Double.POSITIVE_INFINITY;

        outNormal[0] = 0;
        outNormal[1] = 0;
        outNormal[2] = 0;
        if (hitAxis == 0)      outNormal[0] = hitSign;
        else if (hitAxis == 1) outNormal[1] = hitSign;
        else                   outNormal[2] = hitSign;

        return tmin;
    }



    public void sampleInput() {
        // A GUI open means the GLFW callbacks own ALL input routing (keys,
        // chars, clicks). handleClicks must not run at all â€” otherwise the
        // same held ESC that closed a GUI via the callback gets re-detected
        // here next frame (edge state reset by the close) and re-opens it.
        if (net.openvoxel.engine.ui.UIManager.get().hasActiveGUIs()) {
            // Still track edges so the release isn't misread as a press later.
        escWasDown = GLFW.glfwGetKey(window, key("pause")) == GLFW.GLFW_PRESS;
        eWasDown = GLFW.glfwGetKey(window, key("inventory")) == GLFW.GLFW_PRESS;
            leftWasDown = GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
            middleWasDown = GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_MIDDLE) == GLFW.GLFW_PRESS;
            rightWasDown = GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_RIGHT) == GLFW.GLFW_PRESS;
            wPressed = sPressed = aPressed = dPressed = sprintPressed = crouchPressed = false;
            return;
        }
        wPressed = GLFW.glfwGetKey(window, GLFW.GLFW_KEY_W) == GLFW.GLFW_PRESS;
        sPressed = GLFW.glfwGetKey(window, GLFW.GLFW_KEY_S) == GLFW.GLFW_PRESS;
        aPressed = GLFW.glfwGetKey(window, GLFW.GLFW_KEY_A) == GLFW.GLFW_PRESS;
        dPressed = GLFW.glfwGetKey(window, GLFW.GLFW_KEY_D) == GLFW.GLFW_PRESS;
        sprintPressed = GLFW.glfwGetKey(window, GLFW.GLFW_KEY_LEFT_SHIFT) == GLFW.GLFW_PRESS;
        crouchPressed = GLFW.glfwGetKey(window, GLFW.GLFW_KEY_LEFT_CONTROL) == GLFW.GLFW_PRESS;

        handleClicks();
    }

    public void applyMovement(float delta) {
        if (paused) return;
        if (voxelEngine.getLocalPlayer() != null && voxelEngine.getLocalPlayer().dead) return;

        float moveSpeed = 5.0f;
        if (sprintPressed) moveSpeed = 7.0f;
        if (crouchPressed) moveSpeed = 1.4f;
        // In a liquid: per-liquid move factor (water 0.5x, lava 0.3x, ...).
        net.openvoxel.engine.world.block.BlockType liquid = physics.getSubmergedLiquid();
        if (liquid != null) {
            moveSpeed *= net.openvoxel.engine.world.block.LiquidProperties.of(liquid.getId()).moveFactor;
        }

        float yawRad = (float) Math.toRadians(camera.getYaw());
        float fwd = (wPressed ? 1f : 0f) - (sPressed ? 1f : 0f);
        float strafe = (dPressed ? 1f : 0f) - (aPressed ? 1f : 0f);

        float dX = 0f, dZ = 0f;
        if (fwd != 0f || strafe != 0f) {
            // Normalize the input vector: raw W+A added two full-speed
            // vectors and walked diagonals ~1.41x faster than straight.
            float invLen = 1f / (float) Math.sqrt(fwd * fwd + strafe * strafe);
            fwd *= invLen;
            strafe *= invLen;
            dX = (float) (Math.sin(yawRad) * fwd + Math.cos(yawRad) * strafe) * moveSpeed * delta;
            dZ = (float) (-Math.cos(yawRad) * fwd + Math.sin(yawRad) * strafe) * moveSpeed * delta;
        }

        float playerHeight = crouchPressed
                ? net.openvoxel.engine.physics.PlayerDimensions.CROUCH_HEIGHT : PLAYER_HEIGHT;

        if (dX != 0f || dZ != 0f) {
            physics.moveHorizontal(dX, dZ, playerHeight);
        }
    }

    private void handleClicks() {
        double now = GLFW.glfwGetTime();
        boolean leftDown   = GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_LEFT)   == GLFW.GLFW_PRESS;
        boolean middleDown = GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_MIDDLE) == GLFW.GLFW_PRESS;
        boolean rightDown  = GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_RIGHT)  == GLFW.GLFW_PRESS;
        boolean escDown    = GLFW.glfwGetKey(window, key("pause"))        == GLFW.GLFW_PRESS;
        boolean eDown      = GLFW.glfwGetKey(window, key("inventory"))    == GLFW.GLFW_PRESS;
        boolean f3Down     = GLFW.glfwGetKey(window, key("debug"))       == GLFW.GLFW_PRESS;
        boolean tDown      = GLFW.glfwGetKey(window, key("chat"))        == GLFW.GLFW_PRESS;
        boolean iDown      = GLFW.glfwGetKey(window, key("inventoryMenu")) == GLFW.GLFW_PRESS;

        // T: open chat input (MC-style). While a GUI is open the key goes to
        // the GUI's own handler instead — no double-open.
        if (tDown && !tWasDown && !UIManager.get().hasActiveGUIs()) {
            net.openvoxel.engine.ui.ChatHud.setInputOpen(true);
            UIManager.get().openGUI(new net.openvoxel.engine.ui.widgets.ChatScreen(camera,
                    msg -> voxelEngine.sendChat(msg)));
        }
        tWasDown = tDown;

        if (f3Down && !f3WasDown) {
            net.openvoxel.engine.ui.DebugOverlay.toggle();
        }

        // F6: profiler screen (spark-style sampling call tree).
        boolean f6Down = GLFW.glfwGetKey(window, key("profiler")) == GLFW.GLFW_PRESS;
        if (f6Down && !f6WasDown && !UIManager.get().hasActiveGUIs()) {
            UIManager.get().openGUI(new net.openvoxel.engine.ui.ProfilerScreen(camera));
        }
        f6WasDown = f6Down;

        // R: respawn when dead.
        boolean rDown = GLFW.glfwGetKey(window, key("respawn")) == GLFW.GLFW_PRESS;
        if (rDown && !rWasDown && voxelEngine.getLocalPlayer() != null
                && voxelEngine.getLocalPlayer().dead) {
            voxelEngine.respawnLocalPlayer();
        }
        rWasDown = rDown;

        // F5: third-person view (debug player model).
        boolean f5Down = GLFW.glfwGetKey(window, key("perspective")) == GLFW.GLFW_PRESS;
        if (f5Down && !f5WasDown) {
            camera.toggleThirdPerson();
        }
        f5WasDown = f5Down;

        // F3 combos (overlay open or closed — always armed in-game).
        boolean bDown = GLFW.glfwGetKey(window, GLFW.GLFW_KEY_B) == GLFW.GLFW_PRESS;
        boolean lDown = GLFW.glfwGetKey(window, GLFW.GLFW_KEY_L) == GLFW.GLFW_PRESS;
        if (f3Down && bDown && !bWasDown) {
            net.openvoxel.engine.rendering.Renderer r = voxelEngine.getRenderer();
            if (r != null) r.toggleChunkBorders();
        }
        if (f3Down && lDown && !lWasDown) {
            net.openvoxel.engine.rendering.Renderer r = voxelEngine.getRenderer();
            if (r != null) {
                org.joml.Vector3d p = camera.getPosition();
                r.forceRelight((int) Math.floor(p.x) >> 4, (int) Math.floor(p.z) >> 4);
            }
        }
        boolean kDown = GLFW.glfwGetKey(window, GLFW.GLFW_KEY_K) == GLFW.GLFW_PRESS;
        if (f3Down && kDown && !kWasDown) {
            net.openvoxel.engine.rendering.Renderer r = voxelEngine.getRenderer();
            if (r != null) {
                org.joml.Vector3d p = camera.getPosition();
                r.debugDumpChunk((int) Math.floor(p.x) >> 4, (int) Math.floor(p.z) >> 4);
            }
        }
        kWasDown = kDown;
        bWasDown = bDown;
        lWasDown = lDown;

        if (leftDown && !leftWasDown && (now - lastLeftClickTime) >= CLICK_COOLDOWN_SEC) {
            lastLeftClickTime = now;
            if (UIManager.get().hasActiveGUIs()) {
                // GUI clicks are routed by the GLFW mouse-button callback
                // (VoxelEngine.installMenuInput) so they fire even while
                // sampleInput is paused; nothing to do here except swallow.
                leftWasDown = leftDown;
                return;
            }
            // Interact arm swing: every in-world click, hit or miss (MC feel).
            swingInteract();
            Hit hit = pickBlockFromCamera();
            if (hit != null) {
                voxelEngine.getEventManager().fire(new ClickEvent(ClickType.LEFT, hit.x, hit.y, hit.z));
            }
        }

        if (middleDown && !middleWasDown && (now - lastMiddleClickTime) >= CLICK_COOLDOWN_SEC) {
            lastMiddleClickTime = now;
            if (UIManager.get().hasActiveGUIs()) {
                middleWasDown = middleDown;
                return;
            }
            Hit hit = pickBlockFromCamera();
            if (hit != null) {
                voxelEngine.getEventManager().fire(new ClickEvent(ClickType.MIDDLE, hit.x, hit.y, hit.z));
            }
        }

        if (rightDown && !rightWasDown && (now - lastRightClickTime) >= CLICK_COOLDOWN_SEC) {
            lastRightClickTime = now;
            if (UIManager.get().hasActiveGUIs()) {
                rightWasDown = rightDown;
                return;
            }
            swingInteract();
            Hit hit = pickBlockFromCamera();
            if (hit != null) {
                // Fire for ANY hit — the handler decides: doors toggle on the
                // CLICKED cell, slab merges replace the clicked cell, only
                // fresh placement needs the adjacent cell to be free. Gating
                // on the adjacent cell here broke door toggles when the cell
                // past the face was solid (open door against a wall) and slab
                // merging with a block above.
                voxelEngine.getEventManager().fire(new ClickEvent(ClickType.RIGHT, hit.x, hit.y, hit.z, true));
            } else {
                // Miss: fire anyway. Item behaviors (a fishing rod cast at
                // the sky, a throwable) have no block to hit and must still
                // be usable; onBlock=false marks the coords meaningless so
                // the handler skips block interaction and placement.
                voxelEngine.getEventManager().fire(new ClickEvent(ClickType.RIGHT, 0, 0, 0, false));
            }
        }

        if (escDown && !escWasDown && (now - escPressTime) >= CLICK_COOLDOWN_SEC) {
            escPressTime = now;
            // GUI open: the GLFW key callback routes ESC to it (Screen.onKeyPress
            // closes). GUI closed: open the pause menu. Never both â€” the callback
            // only fires onKeyPress when a GUI is active, so no double-toggle.
            if (!UIManager.get().hasActiveGUIs()) {
                // Suppress: the ESC that just closed a GUI via the callback is
                // still held this frame (press began between sampleInput and
                // pollEvents, so escWasDown stayed false). A real re-press
                // takes longer than this window.
                long sinceClose = System.nanoTime() - UIManager.get().getLastCloseNanos();
                if (sinceClose > 200_000_000L) { // 200 ms
                    UIManager.get().openGUI(pauseMenu);
                } else {
                    escWasDown = escDown; // consume the edge
                }
            }
            escWasDown = escDown;
            return;
        }

        if (eDown && !eWasDown && (now - ePressTime) >= CLICK_COOLDOWN_SEC) {
            ePressTime = now;
            if (!UIManager.get().hasActiveGUIs()) {
                // E is the creative palette — server says who's creative
                // (GAME_MODE packet). Survival players get their item
                // inventory instead (same key, like MC).
                net.openvoxel.engine.entity.PlayerEntity lp = voxelEngine.getLocalPlayer();
                if (lp != null && lp.gameMode != net.openvoxel.engine.net.Protocol.MODE_CREATIVE) {
                    if (customInventory != null)
                        UIManager.get().openGUI(customInventory.get());
                } else {
                    UIManager.get().openGUI(inventoryMenu);
                }
            }
            eWasDown = eDown;
            return;
        }

        if (iDown && !iWasDown && (now - iPressTime) >= CLICK_COOLDOWN_SEC) {
            iPressTime = now;
            if (customInventory != null && !UIManager.get().hasActiveGUIs()) {
                UIManager.get().openGUI(customInventory.get());
            }
            iWasDown = iDown;
            return;
        }

        leftWasDown = leftDown;
        middleWasDown = middleDown;
        rightWasDown = rightDown;
        escWasDown = escDown;
        eWasDown = eDown;
        iWasDown = iDown;
        f3WasDown = f3Down;

        hoverHit = pickBlockFromCamera();
    }

    public boolean isJumpPressed() {
        if (paused) return false;
        return GLFW.glfwGetKey(window, GLFW.GLFW_KEY_SPACE) == GLFW.GLFW_PRESS;
    }

    public boolean isSprintPressed() {
        return sprintPressed;
    }

    public boolean isCrouchPressed() {
        if (paused) return false;
        return GLFW.glfwGetKey(window, GLFW.GLFW_KEY_LEFT_CONTROL) == GLFW.GLFW_PRESS;
    }
}
