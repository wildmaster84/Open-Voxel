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
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.Block;

public class Camera {
    private final Vector3d position;
    private float pitch, yaw;
    private Matrix4f projection;
    private final Matrix4f viewMatrix = new Matrix4f();
    private boolean viewDirty = true;
    private static final Vector3f AXIS_X = new Vector3f(1, 0, 0);
    private static final Vector3f AXIS_Y = new Vector3f(0, 1, 0);
    private final float FOV = 71f;
    private final float NEAR = 0.1f;
    private final float FAR = 1000f;
    private int width, height, renderDistance;
    private int viewportRevision;
    private World world;
    private InputHandler input;

    private AbstractBlock block = new AbstractBlock(BlockRegistry.AIR);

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

    public Matrix4f getViewMatrix() {
        if (viewDirty) {
            Matrix4f view = viewMatrix;
            boolean front = thirdPersonMode == 2;
            view.identity()
                .translate(0f, 0f, thirdPersonMode == 0 ? 0f : -4f)
                .rotate((float)Math.toRadians(front ? -pitch : pitch), AXIS_X)
                .rotate((float)Math.toRadians(front ? yaw + 180f : yaw), AXIS_Y);
            viewDirty = false;
        }
        return viewMatrix;
    }

    public Matrix4f getProjectionMatrix() {
        return projection;
    }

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

    public int getViewportRevision() { return viewportRevision; }
    
    public int[] getAspect() {
        return new int[]{width, height};
    }

    public int getRenderDistance() {
        return renderDistance;
    }

    public void setRenderDistance(int renderDistance) {
        this.renderDistance = renderDistance;
    }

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

    /** Middle-click pick: returns the block type the player picked (with
     *  pickResult applied), or null when nothing valid is under the crosshair. */
    public net.openvoxel.engine.world.block.Block pickBlock() {
        Hit h = input.pickBlockFromCamera();
        if (h == null) return null;

        if (h.y < 0 || h.y >= Chunk.HEIGHT) return null;

        final int cx = Math.floorDiv(h.x, Chunk.SIZE);
        final int cz = Math.floorDiv(h.z, Chunk.SIZE);
        final Chunk c = world.getChunk(cx, cz);
        if (c == null) return null;

        final int lx = Math.floorMod(h.x, Chunk.SIZE);
        final int lz = Math.floorMod(h.z, Chunk.SIZE);
        
        AbstractBlock picked = c.getBlock(lx, h.y, lz);
        if (picked == null || picked.getBlock() == null) return null;
        net.openvoxel.engine.world.block.Block type = picked.getBlock();
        net.openvoxel.engine.world.block.Block result =
                type.pickResult() != type ? type.pickResult() : type;
        // The hand visual is NOT set here: the server owns the hand, and the
        // inventory sync that answers the pick drives setBlockInHand.
        return result;
    }
    
    public AbstractBlock getBlockInHand() {
        return block;
    }
    
    public void setBlockInHand(AbstractBlock block) {
        this.block = block;
    }
}
