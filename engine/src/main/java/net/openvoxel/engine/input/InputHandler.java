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
import net.openvoxel.engine.physics.PhysicsEngine;
import net.openvoxel.engine.physics.AABB;
import net.openvoxel.engine.physics.Collision;
import net.openvoxel.engine.entity.Entity;

import org.lwjgl.glfw.GLFW;
import org.joml.Vector3f;

public class InputHandler {
    private long window;
    private Camera camera;
    private PhysicsEngine physics;
    private double lastMouseX, lastMouseY;
    private boolean firstMouse = true;
    private int lastCursorMode = -1;

    private static final double CLICK_COOLDOWN_SEC = 0.05;
    private static final float PICK_MAX_DIST = 6.0f;

    private double lastLeftClickTime = 0.0;
    private double lastMiddleClickTime = 0.0;
    private double lastRightClickTime = 0.0;
    private double escPressTime = 0.0;
    private double ePressTime = 0.0;
    private double iPressTime = 0.0;
    private boolean iWasDown = false;
    private java.util.function.Supplier<net.openvoxel.engine.gui.GUI> customInventory;
    private java.util.function.Supplier<net.openvoxel.engine.gui.GUI> creativeInventory;
    private java.util.function.Supplier<net.openvoxel.engine.gui.GUI> customCrafting;

    private static int key(String action) {
        return net.openvoxel.engine.Settings.get().bind(action);
    }

    public void setCustomInventory(java.util.function.Supplier<net.openvoxel.engine.gui.GUI> factory) {
        this.customInventory = factory;
    }

    public void setCreativeInventory(java.util.function.Supplier<net.openvoxel.engine.gui.GUI> factory) {
        this.creativeInventory = factory;
    }

    public void setCustomCrafting(java.util.function.Supplier<net.openvoxel.engine.gui.GUI> factory) {
        this.customCrafting = factory;
    }

    public void swallowInventoryKeys() {
        eWasDown = true;
        iWasDown = true;
    }

    private static final float PLAYER_WIDTH = net.openvoxel.engine.physics.PlayerDimensions.WIDTH;
    private static final float PLAYER_DEPTH = net.openvoxel.engine.physics.PlayerDimensions.DEPTH;
    private static final float PLAYER_HEIGHT = net.openvoxel.engine.physics.PlayerDimensions.HEIGHT;
    private static final float EYE_HEIGHT = net.openvoxel.engine.physics.PlayerDimensions.EYE_HEIGHT;
    private static final float RAY_EPS = 1e-4f;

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
    private boolean cWasDown = false;
    private boolean tWasDown = false;

    private Hit hoverHit;
    private VoxelEngine voxelEngine;

    private boolean wPressed, sPressed, aPressed, dPressed;
    private boolean sprintPressed, crouchPressed;
    public boolean paused = false;

    PauseMenu pauseMenu;

    public static volatile java.util.function.IntConsumer hotbarScrollHook;

    public InputHandler(long window, Camera camera, PhysicsEngine physics, VoxelEngine voxelEngine) {
        this.voxelEngine = voxelEngine;
        this.window = window;
        this.camera = camera;
        this.physics = physics;
        camera.setInput(this);

        GLFW.glfwSetInputMode(window, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_DISABLED);
        if (GLFW.glfwRawMouseMotionSupported()) {
            GLFW.glfwSetInputMode(window, GLFW.GLFW_RAW_MOUSE_MOTION, GLFW.GLFW_TRUE);
        }
        GLFW.glfwSetKeyCallback(window, (win, key, scancode, action, mods) -> {
            if (action == GLFW.GLFW_PRESS && UIManager.get().hasActiveGUIs()) {
                UIManager.get().onKeyPress(key);
            }
            if (action != GLFW.GLFW_PRESS) return;
            if (UIManager.get().hasActiveGUIs()) return;
        });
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
        GLFW.glfwSetWindowFocusCallback(window, (win, focused) -> {
            firstMouse = true;
        });
        GLFW.glfwSetCursorPosCallback(window, (win, xpos, ypos) -> {
            int cursorMode = GLFW.glfwGetInputMode(window, GLFW.GLFW_CURSOR);
            if (firstMouse || cursorMode != lastCursorMode) {
                lastMouseX = xpos;
                lastMouseY = ypos;
                firstMouse = false;
                lastCursorMode = cursorMode;
                return;
            }

            if (cursorMode != GLFW.GLFW_CURSOR_DISABLED) return;
            if (paused) return;
            if (GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_FOCUSED) == GLFW.GLFW_FALSE) {
                firstMouse = true;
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
    }

    private boolean aabbIntersects(double minAx, double minAy, double minAz, double maxAx, double maxAy, double maxAz,
                                   double minBx, double minBy, double minBz, double maxBx, double maxBy, double maxBz) {
        return (minAx < maxBx && maxAx > minBx)
            && (minAy < maxBy && maxAy > minBy)
            && (minAz < maxBz && maxAz > minBz);
    }

    public boolean intersectsPlayer(int bx, int by, int bz, long state) {
        BlockType type = BlockType.fromId(BlockState.typeId(state));
        org.joml.Vector3d p = camera.getPosition();
        net.openvoxel.engine.entity.PlayerEntity lp =
                voxelEngine != null ? voxelEngine.getLocalPlayer() : null;
        double halfW = (lp != null ? lp.width : PLAYER_WIDTH) * 0.5;
        double halfD = (lp != null ? lp.depth : PLAYER_DEPTH) * 0.5;
        double pMinX = p.x - halfW, pMaxX = p.x + halfW;
        double pMinZ = p.z - halfD, pMaxZ = p.z + halfD;
        double height = lp != null ? lp.height
                : (crouchPressed ? net.openvoxel.engine.physics.PlayerDimensions.CROUCH_HEIGHT : PLAYER_HEIGHT);
        double offsetY = lp != null ? lp.hitboxOffsetY : 0.0;
        double pMinY = p.y + offsetY, pMaxY = pMinY + height;
        java.util.List<AABB> boxes =
                (type.getShape() == net.openvoxel.engine.world.block.BlockShape.STAIRS)
                        ? net.openvoxel.engine.world.block.StairCorners.collisionBoxes(
                                camera.getWorld(), bx, by, bz, state)
                        : type.getShape().collisionBoxes(state);
        for (AABB box : boxes) {
            if (aabbIntersects(pMinX, pMinY, pMinZ, pMaxX, pMaxY, pMaxZ,
                    bx + box.minX, by + box.minY, bz + box.minZ,
                    bx + box.maxX, by + box.maxY, bz + box.maxZ)) return true;
        }
        return false;
    }

    private static long getStateAt(World world, int x, int y, int z) {
        if (y < 0 || y >= Chunk.HEIGHT) return BlockState.make(BlockType.AIR.getId());
        return world.getState(x, y, z);
    }

    public static final class Hit {
        public final int x, y, z;
        public final int nx, ny, nz;
        public final float fx, fy, fz;
        public final boolean entity;
        public final int entityId;

        Hit(int x, int y, int z, int nx, int ny, int nz, float fx, float fy, float fz) {
            this.x = x; this.y = y; this.z = z;
            this.nx = nx; this.ny = ny; this.nz = nz;
            this.fx = fx; this.fy = fy; this.fz = fz;
            this.entity = false;
            this.entityId = 0;
        }

        Hit(Entity e) {
            this.x = (int) Math.floor(e.position.x);
            this.y = (int) Math.floor(e.position.y);
            this.z = (int) Math.floor(e.position.z);
            this.nx = 0; this.ny = 0; this.nz = 0;
            this.fx = 0; this.fy = 0; this.fz = 0;
            this.entity = true;
            this.entityId = e.entityId;
        }
    }

    public Hit getHoverHit() { return hoverHit; }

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

            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        int bx = vx + dx, by = vy + dy, bz = vz + dz;
                        long bs = getStateAt(w, bx, by, bz);
                        BlockType bt = BlockType.fromId(BlockState.typeId(bs));
                        if (bt == BlockType.AIR || bt.isLiquid()) continue;
                        java.util.List<AABB> boxes =
                            (bt.getShape() == net.openvoxel.engine.world.block.BlockShape.STAIRS)
                                ? net.openvoxel.engine.world.block.StairCorners.collisionBoxes(w, bx, by, bz, bs)
                                : bt.getShape().collisionBoxes(bs);
                        for (AABB localBox : boxes) {
                            double minX = bx + localBox.minX;
                            double minY = by + localBox.minY;
                            double minZ = bz + localBox.minZ;
                            double maxX = bx + localBox.maxX;
                            double maxY = by + localBox.maxY;
                            double maxZ = bz + localBox.maxZ;
                            int[] nOut = new int[3];
                            double tHit = rayIntersectAABB(eye, dir,
                                    minX, minY, minZ,
                                    maxX, maxY, maxZ,
                                    nOut);

                            if (tHit >= 0 && tHit <= PICK_MAX_DIST && tHit < bestT) {
                                bestT = tHit;
                                double hx = eye.x + dir.x * tHit - bx;
                                double hy = eye.y + dir.y * tHit - by;
                                double hz = eye.z + dir.z * tHit - bz;
                                bestHit = new Hit(bx, by, bz, nOut[0], nOut[1], nOut[2],
                                        (float) Math.max(0, Math.min(1, hx)),
                                        (float) Math.max(0, Math.min(1, hy / Math.max(1.0, localBox.maxY))),
                                        (float) Math.max(0, Math.min(1, hz)));
                            }
                        }
                    }
                }
            }
        }

        if (w != null) {
            Entity self = voxelEngine.getLocalPlayer();
            for (Entity e : w.entities()) {
                if (e == self || !e.solid) continue;
                double tE = Collision.rayObb(eye, dir, e);
                if (tE >= 0 && tE <= PICK_MAX_DIST && tE < bestT) {
                    bestT = tE;
                    bestHit = new Hit(e);
                }
            }
        }

        return bestHit;
    }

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

        if (hitAxis == -1) {
            double dx0 = origin.x - minX, dx1 = maxX - origin.x;
            double dy0 = origin.y - minY, dy1 = maxY - origin.y;
            double dz0 = origin.z - minZ, dz1 = maxZ - origin.z;
            double best = dx0; hitAxis = 0; hitSign = -1;
            if (dx1 < best) { best = dx1; hitAxis = 0; hitSign = 1; }
            if (dy0 < best) { best = dy0; hitAxis = 1; hitSign = -1; }
            if (dy1 < best) { best = dy1; hitAxis = 1; hitSign = 1; }
            if (dz0 < best) { best = dz0; hitAxis = 2; hitSign = -1; }
            if (dz1 < best) { best = dz1; hitAxis = 2; hitSign = 1; }
            tmin = 0;
        }

        outNormal[0] = 0;
        outNormal[1] = 0;
        outNormal[2] = 0;
        if (hitAxis == 0)      outNormal[0] = hitSign;
        else if (hitAxis == 1) outNormal[1] = hitSign;
        else                   outNormal[2] = hitSign;

        return tmin;
    }



    public void sampleInput() {
        if (net.openvoxel.engine.ui.UIManager.get().hasActiveGUIs()) {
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
        net.openvoxel.engine.world.block.BlockType liquid = physics.getSubmergedLiquid();
        if (liquid != null) {
            moveSpeed *= net.openvoxel.engine.world.block.LiquidProperties.of(liquid.getId()).moveFactor;
        }

        float yawRad = (float) Math.toRadians(camera.getYaw());
        float fwd = (wPressed ? 1f : 0f) - (sPressed ? 1f : 0f);
        float strafe = (dPressed ? 1f : 0f) - (aPressed ? 1f : 0f);

        float dX = 0f, dZ = 0f;
        if (fwd != 0f || strafe != 0f) {
            float invLen = 1f / (float) Math.sqrt(fwd * fwd + strafe * strafe);
            fwd *= invLen;
            strafe *= invLen;
            dX = (float) (Math.sin(yawRad) * fwd + Math.cos(yawRad) * strafe) * moveSpeed * delta;
            dZ = (float) (-Math.cos(yawRad) * fwd + Math.sin(yawRad) * strafe) * moveSpeed * delta;
        }

        net.openvoxel.engine.entity.PlayerEntity lp =
                voxelEngine != null ? voxelEngine.getLocalPlayer() : null;
        float playerHeight = lp != null
                ? (float) (crouchPressed
                        ? Math.min(lp.standHeight, net.openvoxel.engine.physics.PlayerDimensions.CROUCH_HEIGHT)
                        : lp.standHeight)
                : (crouchPressed ? net.openvoxel.engine.physics.PlayerDimensions.CROUCH_HEIGHT : PLAYER_HEIGHT);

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
        boolean cDown      = GLFW.glfwGetKey(window, key("crafting"))      == GLFW.GLFW_PRESS;

        if (tDown && !tWasDown && !UIManager.get().hasActiveGUIs()) {
            net.openvoxel.engine.ui.ChatHud.setInputOpen(true);
            UIManager.get().openGUI(new net.openvoxel.engine.ui.widgets.ChatScreen(camera,
                    msg -> voxelEngine.sendChat(msg)));
        }
        tWasDown = tDown;

        if (f3Down && !f3WasDown) {
            net.openvoxel.engine.ui.DebugOverlay.toggle();
        }

        boolean f6Down = GLFW.glfwGetKey(window, key("profiler")) == GLFW.GLFW_PRESS;
        if (f6Down && !f6WasDown && !UIManager.get().hasActiveGUIs()) {
            UIManager.get().openGUI(new net.openvoxel.engine.ui.ProfilerScreen(camera));
        }
        f6WasDown = f6Down;

        boolean rDown = GLFW.glfwGetKey(window, key("respawn")) == GLFW.GLFW_PRESS;
        if (rDown && !rWasDown && voxelEngine.getLocalPlayer() != null
                && voxelEngine.getLocalPlayer().dead) {
            voxelEngine.respawnLocalPlayer();
        }
        rWasDown = rDown;

        boolean f5Down = GLFW.glfwGetKey(window, key("perspective")) == GLFW.GLFW_PRESS;
        if (f5Down && !f5WasDown) {
            camera.toggleThirdPerson();
        }
        f5WasDown = f5Down;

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
                leftWasDown = leftDown;
                return;
            }
            swingInteract();
            Hit hit = pickBlockFromCamera();
            if (hit != null) {
                voxelEngine.getEventManager().fire(new ClickEvent(ClickType.LEFT, hit.x, hit.y, hit.z,
                        true, hit.entity, hit.entityId));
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
                voxelEngine.getEventManager().fire(new ClickEvent(ClickType.MIDDLE, hit.x, hit.y, hit.z,
                        true, hit.entity, hit.entityId));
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
                voxelEngine.getEventManager().fire(new ClickEvent(ClickType.RIGHT, hit.x, hit.y, hit.z,
                        true, hit.entity, hit.entityId));
            } else {
                voxelEngine.getEventManager().fire(new ClickEvent(ClickType.RIGHT, 0, 0, 0, false));
            }
        }

        if (escDown && !escWasDown && (now - escPressTime) >= CLICK_COOLDOWN_SEC) {
            escPressTime = now;
            if (!UIManager.get().hasActiveGUIs()) {
                long sinceClose = System.nanoTime() - UIManager.get().getLastCloseNanos();
                if (sinceClose > 200_000_000L) {
                    UIManager.get().openGUI(pauseMenu);
                } else {
                    escWasDown = escDown;
                }
            }
            escWasDown = escDown;
            return;
        }

        if (eDown && !eWasDown && (now - ePressTime) >= CLICK_COOLDOWN_SEC) {
            ePressTime = now;
            if (!UIManager.get().hasActiveGUIs()) {
                net.openvoxel.engine.entity.PlayerEntity lp = voxelEngine.getLocalPlayer();
                if (lp != null && lp.gameMode != net.openvoxel.engine.net.Protocol.MODE_CREATIVE) {
                    if (customInventory != null)
                        UIManager.get().openGUI(customInventory.get());
                } else {
                    if (creativeInventory != null)
                        UIManager.get().openGUI(creativeInventory.get());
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

        if (cDown && !cWasDown && !UIManager.get().hasActiveGUIs()) {
            if (customCrafting != null) UIManager.get().openGUI(customCrafting.get());
            cWasDown = cDown;
            return;
        }

        leftWasDown = leftDown;
        middleWasDown = middleDown;
        rightWasDown = rightDown;
        escWasDown = escDown;
        eWasDown = eDown;
        iWasDown = iDown;
        cWasDown = cDown;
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
