package net.openvoxel.engine.rendering;

import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;

import net.openvoxel.engine.input.InputHandler;
import net.openvoxel.engine.input.InputHandler.Hit;
import net.openvoxel.engine.world.AbstractBlock;
import net.openvoxel.engine.world.AbstractBlock.Facing;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.block.BlockType;
import net.openvoxel.engine.world.block.BlockState;

public class Camera {
    /** World position, f64 — f32 quantized past ~16.7M blocks (the far-world
     *  shake). The view matrix carries NO translation; the renderer places
     *  geometry relative to this position with f64 subtraction. */
    private final Vector3d position;
    private float pitch, yaw;
    private Matrix4f projection;
    /** Cached view matrix — getViewMatrix() used to allocate a Matrix4f +
     *  2 Vector3f per call, and it is called several times per frame. The
     *  view depends ONLY on pitch/yaw/thirdPersonMode (it carries no
     *  translation, so position never invalidates it); recomputed on a
     *  dirty flag. Callers must treat the returned matrix as read-only. */
    private final Matrix4f viewMatrix = new Matrix4f();
    private boolean viewDirty = true;
    private static final Vector3f AXIS_X = new Vector3f(1, 0, 0);
    private static final Vector3f AXIS_Y = new Vector3f(0, 1, 0);
    private final float FOV = 71f;
    private final float NEAR = 0.1f;
    private final float FAR = 1000f;
    private int width, height, renderDistance;
    /** Bumped by setAspect (the framebuffer-size callback) so callers can
     *  cache window-size queries and refresh only on resize. */
    private int viewportRevision;
    private World world;
    private InputHandler input;

    private AbstractBlock block = new AbstractBlock(BlockType.AIR);

    public Camera(int width, int height, int levelY, int renderDistance, World world) {
        this.world = world;
        this.width = width;
        this.height = height;
        this.renderDistance = renderDistance;
        position = new Vector3d(8, levelY, 30);
        pitch = -30;
        yaw = 0;
        projection = new Matrix4f().perspective((float)Math.toRadians(FOV), (float)width/height, NEAR, FAR);
    }
    
    public void setInput(InputHandler input) {
        this.input = input;
    }

    /** Cached — recompute only when pitch/yaw/third-person changed. The
     *  returned instance is SHARED: callers must not mutate it (all current
     *  callers only read / copy out of it). */
    public Matrix4f getViewMatrix() {
        if (viewDirty) {
            Matrix4f view = viewMatrix;
            boolean front = thirdPersonMode == 2;
            view.identity()
                // F5 boom (must be FIRST — before rotations, the whole scene
                // shifts 4 blocks along view z so the player sits in front of the
                // camera; appending it after R swings the player in an arc and
                // jams the model into the near plane). Back view booms -z; front
                // view booms +z and mirrors yaw/pitch so the camera faces the
                // player.
                .translate(0f, 0f, thirdPersonMode == 0 ? 0f : -4f)
                .rotate((float)Math.toRadians(front ? -pitch : pitch), AXIS_X)
                .rotate((float)Math.toRadians(front ? yaw + 180f : yaw), AXIS_Y);
            viewDirty = false;
        }
        return viewMatrix;
    }

    /** Cached projection — recomputed by setAspect. The returned instance is
     *  SHARED: callers must not mutate it (all current callers only read /
     *  copy out of it). */
    public Matrix4f getProjectionMatrix() {
        return projection;
    }

    /** Eye height above the feet position, for camera-relative rendering. */
    public static final double EYE_OFFSET = 1.6;

    public Vector3d getPosition() {
        return position;
    }
    
    public AbstractBlock.Facing getFacing() {
        float yaw = ((this.yaw % 360f) + 360f) % 360f;
        if (yaw >= 45f && yaw < 135f)   return Facing.EAST;
        if (yaw >= 135f && yaw < 225f)  return Facing.SOUTH;
        if (yaw >= 225f && yaw < 315f)  return Facing.WEST;
        return Facing.NORTH;
    }
    
    public AbstractBlock.Facing getFacingReversed() {
        float yaw = ((this.yaw % 360f) + 360f) % 360f;
        if (yaw >= 45f && yaw < 135f)   return Facing.WEST;
        if (yaw >= 135f && yaw < 225f)  return Facing.NORTH;
        if (yaw >= 225f && yaw < 315f)  return Facing.EAST;
        return Facing.SOUTH;
    }

    public void setPitch(float pitch) { this.pitch = pitch; viewDirty = true; }
    public float getPitch() { return pitch; }
    public void setYaw(float yaw) { this.yaw = yaw; viewDirty = true; }
    public float getYaw() { return yaw; }

    public void setPosition(Vector3d pos) { this.position.set(pos); }
    public void setPosition(double x, double y, double z) { this.position.set(x, y, z); }
    public void setAspect(int w, int h) {
        this.width = w;
        this.height = h;
        projection = new Matrix4f().perspective((float)Math.toRadians(FOV), (float)width/height, NEAR, FAR);
        viewportRevision++;
    }

    /** Monotonic counter of viewport changes (see setAspect). */
    public int getViewportRevision() { return viewportRevision; }
    
    public int[] getAspect() {
        return new int[]{width, height};
    }

    public int getRenderDistance() {
        return renderDistance;
    }

    /** Live update — World/Renderer read this every frame, so chunk
     *  load/unload and fog follow immediately, no rebuild needed. */
    public void setRenderDistance(int renderDistance) {
        this.renderDistance = renderDistance;
    }

    /**
     * F5 view mode: 0 = first person, 1 = third person (behind), 2 = third
     * person (front, facing the player — MC-style). In front mode the camera
     * boom moves to +z, yaw is mirrored 180° and pitch is inverted so the
     * camera keeps tracking the player's face while mouse movement feels
     * natural (MC behaviour).
     */
    private int thirdPersonMode = 0;
    public boolean isThirdPerson() { return thirdPersonMode != 0; }
    public boolean isThirdPersonFront() { return thirdPersonMode == 2; }
    public void toggleThirdPerson() { thirdPersonMode = (thirdPersonMode + 1) % 3; viewDirty = true; }

    public World getWorld() {
        return world;
    }
    
    public InputHandler getInputHandler() {
        return input;
    }

    public void pickBlock() {
        Hit h = input.pickBlockFromCamera();
        if (h == null) return;

        if (h.y < 0 || h.y >= Chunk.HEIGHT) return;

        final int cx = Math.floorDiv(h.x, Chunk.SIZE);
        final int cz = Math.floorDiv(h.z, Chunk.SIZE);
        final Chunk c = world.getChunk(cx, cz);
        if (c == null) return;

        final int lx = Math.floorMod(h.x, Chunk.SIZE);
        final int lz = Math.floorMod(h.z, Chunk.SIZE);
        
        AbstractBlock picked = c.getBlock(lx, h.y, lz);
        // Structural halves (door top) pick as their item form.
        if (picked != null && picked.getType() != null
                && picked.getType().pickResult() != picked.getType()) {
            this.block = new AbstractBlock(picked.getType().pickResult());
        } else {
            this.block = picked;
        }
    }
    
    public AbstractBlock getBlockInHand() {
        return block;
    }
    
    public void setBlockInHand(AbstractBlock block) {
        this.block = block;
    }
}
