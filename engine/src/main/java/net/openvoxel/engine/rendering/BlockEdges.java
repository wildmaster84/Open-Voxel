package net.openvoxel.engine.rendering;

import net.openvoxel.engine.world.block.Block;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.RenderLayer;
import net.openvoxel.engine.world.block.model.BlockModel;

/** Topological edges of a canonical opaque cube face. A different texture,
 * AO, lighting, mesh, section or chunk does not turn a flat join into an edge. */
final class BlockEdges {
    static final long UNKNOWN = -1L;
    private BlockEdges() {}

    static int mask(FaceRenderer.StateProbe probe, int x, int y, int z, int face) {
        int[] n = FaceRenderer.FaceDirection.get(face);
        int ux = face < 2 || face >= 4 ? 1 : 0, uz = 1 - ux;
        int vy = face < 2 ? 0 : 1, vz = 1 - vy;
        int result = 0;
        if (turn(probe,x,y,z,face,n,-ux,0,-uz)) result |= GreedyFaces.U_MIN;
        if (turn(probe,x,y,z,face,n, ux,0, uz)) result |= GreedyFaces.U_MAX;
        if (turn(probe,x,y,z,face,n,0,-vy,-vz)) result |= GreedyFaces.V_MIN;
        if (turn(probe,x,y,z,face,n,0, vy, vz)) result |= GreedyFaces.V_MAX;
        return result;
    }

    private static boolean turn(FaceRenderer.StateProbe probe, int x, int y, int z,
                                int face, int[] n, int dx, int dy, int dz) {
        int sx=x+dx, sy=y+dy, sz=z+dz;
        long neighbor = probe.at(sx,sy,sz);
        // Never invent chunk-border contours while terrain isn't loaded.
        if (neighbor == UNKNOWN) return false;
        Block b = BlockRegistry.byId(BlockState.typeId(neighbor));
        if (b == BlockRegistry.AIR || b.isLiquid()) return true;
        BlockModel model = b.model(neighbor);
        if (model == null) return true;
        if (!model.fullCube) {
            // A top slab, for instance, can continue a cube's top surface.
            // Suppress a whole-unit contour even for a partial coplanar join.
            return !coplanarJoin(model,face,dx,dy,dz);
        }
        // A coplanar neighbour is flat unless an opaque cube in front of
        // it causes a genuine concave step (the face above/alongside is blocked).
        long diagonal = probe.at(sx+n[0],sy+n[1],sz+n[2]);
        if (diagonal == UNKNOWN) return false;
        Block d = BlockRegistry.byId(BlockState.typeId(diagonal));
        return d != BlockRegistry.AIR && !d.isLiquid() && !d.isFoliage()
                && d.renderLayer() == RenderLayer.OPAQUE && d.occludes(diagonal);
    }

    private static boolean coplanarJoin(BlockModel model, int face, int dx, int dy, int dz) {
        int axis = face < 2 ? 1 : face < 4 ? 0 : 2;
        float plane = (face == 0 || face == 3 || face == 5) ? 1f : 0f;
        int tangent = dx != 0 ? 0 : dy != 0 ? 1 : 2;
        float border = dx+dy+dz > 0 ? 0f : 1f;
        int along = 3-axis-tangent;
        for (int i=0;i<model.quads.length;i++) {
            if (model.quadFaces[i] != face) continue;
            float[] q=model.quads[i];
            float min=Float.POSITIVE_INFINITY,max=Float.NEGATIVE_INFINITY;
            boolean planar=true;
            for (int j=0;j<q.length;j+=5) {
                if (Math.abs(q[j+axis]-plane)>0.0001f) {planar=false;break;}
                if (Math.abs(q[j+tangent]-border)<=0.0001f) {
                    min=Math.min(min,q[j+along]);max=Math.max(max,q[j+along]);
                }
            }
            if (planar && max-min>0.0001f) return true;
        }
        return false;
    }
}
