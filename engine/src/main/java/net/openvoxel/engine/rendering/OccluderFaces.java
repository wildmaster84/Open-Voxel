package net.openvoxel.engine.rendering;

import java.util.Arrays;

/** A separate material-independent bit mask of ACTUALLY emitted canonical
 * opaque cube faces. No inferred solid volumes, foliage, glass, doors,
 * liquids or missing neighboring surfaces can become occluders.
 * Merge coplanar faces irrespective of their texture/lighting/edge flags. */
final class OccluderFaces {
    static final long[] EMPTY = new long[0];
    private static final int MAX=96;
    private final int[] rows=new int[6*16*16];
    private final long[] best=new long[MAX];
    private final int[] areas=new int[MAX];
    private int count,minimum,indexMin;
    private boolean used;

    void reset(){Arrays.fill(rows,0);count=0;minimum=0;indexMin=0;used=false;}
    void put(int face,int x,int y,int z){
        int plane=face<2?y:face<4?x:z;
        int u=face<2||face>=4?x:z;
        int v=face<2?z:y;
        rows[(face*16+plane)*16+v]|=1<<u;
        used=true;
    }
    void flush(int sy){
        if(!used)return;
        for(int p=0;p<96;p++){
            int base=p*16,face=p>>>4,plane=p&15;
            for(int v=0;v<16;v++)while(rows[base+v]!=0){
                int u=Integer.numberOfTrailingZeros(rows[base+v]);
                int w=Integer.numberOfTrailingZeros(~(rows[base+v]>>>u));
                w=Math.min(w,16-u);
                int mask=((1<<w)-1)<<u;
                int h=1;while(v+h<16&&(rows[base+v+h]&mask)==mask)h++;
                for(int j=0;j<h;j++)rows[base+v+j]&=~mask;
                int area=w*h;
                if(area<4)continue; // tiny rectangles rarely cover a full coarse tile
                int absolutePlane=face<2?sy+plane:plane;
                if(face==0||face==3||face==5)absolutePlane++;
                int absoluteV=face<2?v:sy+v;
                offer(pack(face,absolutePlane,u,absoluteV,w,h),area);
            }
        }
        used=false;
    }
    private void offer(long rect,int area){
        if(count<MAX){
            best[count]=rect;areas[count++]=area;
            if(count==MAX)recalcMin();
        }else if(area>minimum){
            best[indexMin]=rect;areas[indexMin]=area;recalcMin();
        }
    }
    private void recalcMin(){
        minimum=areas[0];indexMin=0;
        for(int i=1;i<count;i++)if(areas[i]<minimum){minimum=areas[i];indexMin=i;}
    }
    long[] finish(){
        if(count==0)return EMPTY;
        // Large faces first for a bounded near-terrain occlusion budget.
        for(int i=1;i<count;i++){
            long r=best[i];int a=areas[i],j=i-1;
            while(j>=0&&areas[j]<a){best[j+1]=best[j];areas[j+1]=areas[j];j--;}
            best[j+1]=r;areas[j+1]=a;
        }
        return Arrays.copyOf(best,count);
    }
    static long pack(int face,int plane,int u,int v,int w,int h){
        return face|((long)plane<<3)|((long)u<<13)|((long)v<<17)|((long)(w-1)<<27)|((long)(h-1)<<31);
    }
    static int face(long r){return (int)(r&7);}
    static int plane(long r){return (int)((r>>>3)&1023);}
    static int u(long r){return (int)((r>>>13)&15);}
    static int v(long r){return (int)((r>>>17)&1023);}
    static int width(long r){return (int)((r>>>27)&15)+1;}
    static int height(long r){return (int)((r>>>31)&15)+1;}
}
