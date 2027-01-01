package net.openvoxel.engine.rendering;

/** Render-thread terrain residency policy. Bound allocation-sized mesh
 * bytes, leave space for replacement/fence-retired ranges, and keep a
 * complete nearest square rather than randomly losing distant chunks. */
final class TerrainMeshBudget {
    static final long MIB=1L<<20;
    static final int NEAR_RESIDENCY=12;
    private static final boolean DIRECTIONAL=!Boolean.getBoolean("openvoxel.disableTerrainPrefetch");
    static boolean directional(int requested){return requested>=32&&DIRECTIONAL;}
    static boolean prefetch(org.joml.FrustumIntersection frustum,int cx,int cz,double camX,double camY,double camZ,float minY,float maxY){
        float x=(float)(cx*16.0-camX),z=(float)(cz*16.0-camZ),y=(float)-(camY+Camera.EYE_OFFSET);
        // A broad motion/turn margin, not a tight screen-frustum or an LOD.
        float pad=24f+.18f*(float)Math.sqrt(x*x+z*z);
        return frustum.testAab(x-pad,y+minY-pad,z-pad,x+16+pad,y+maxY+pad,z+16+pad);
    }
    long limit, used;
    int requested=-1,radius=-1;
    boolean limited(){return requested>=0&&radius<requested;}
    void configure(long arenaBytes){
        long ceiling=arenaBytes>0?arenaBytes*3/4:256*MIB;
        long requestedMB=Math.max(16,Math.min(2048,Integer.getInteger("openvoxel.terrainMeshMB",(int)(ceiling/MIB))));
        limit=Math.min(ceiling,requestedMB*MIB);
    }
    void request(int requested){
        if(this.requested!=requested){this.requested=requested;radius=requested;}
    }
    void reset(){used=0;requested=-1;radius=-1;}
    static long allocation(long size){
        if(size<=0)return 0;
        return Math.max(256,Long.highestOneBit(size-1)<<1);
    }
    static long cost(ChunkMesher.Result result){
        long bytes=0;
        for(java.util.List<ChunkMesher.Piece> pass:java.util.List.of(result.opaque,result.cutout,result.translucent))
            for(ChunkMesher.Piece p:pass)if(p.verts.size>0)
                bytes+=allocation(p.verts.size+ChunkMesher.BYTES_PER_VERTEX-1)+allocation(p.verts.idxSize)+256;
        return bytes;
    }
    boolean fits(long oldBytes,long nextBytes){return used-oldBytes+nextBytes<=limit;}
    /** Rings contain the cost at each Chebyshev distance, including incoming
     * replacement delta. Return the largest complete square under the budget.
     * 15% hysteresis avoids thrashing while moving across chunk boundaries. */
    int shrink(long[] rings){
        long target=limit*85/100,total=0;
        int next=0;
        for(int r=0;r<=radius&&r<rings.length;r++){
            total+=rings[r];
            if(total>target)break;
            next=r;
        }
        radius=Math.max(0,Math.min(radius-1,next));
        return radius;
    }
    static int distance(long key,int cx,int cz){
        return (int)Math.min(Integer.MAX_VALUE,Math.max(Math.abs((long)(int)(key>>32)-cx),Math.abs((long)(int)key-cz)));
    }
}
