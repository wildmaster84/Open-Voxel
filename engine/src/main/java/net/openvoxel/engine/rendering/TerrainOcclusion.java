package net.openvoxel.engine.rendering;

import org.joml.Matrix4f;
import java.util.Arrays;

/** A small conservative software depth buffer, rebuilt only with visibility.
 * A tile is filled only when the ENTIRE tile lies inside an actual front-facing
 * opaque quad, after erosion for the allowed eye translation and quantization.
 * An AABB is rejected only if its motion-expanded screen rectangle is wholly
 * inside the screen and EVERY touched tile is strictly nearer.
 *
 * Distances are clip.w (positive eye-space depth). No previous-frame depth,
 * occlusion queries, GPU readbacks or inferred solid bounding-box occluders.
 * Uncertain results (near plane, screen border, tiny faces, budget) draw.
 */
final class TerrainOcclusion {
    static final int WIDTH=112, HEIGHT=64;
    private static final int FACE_BUDGET=2200;
    private static final float EPS=.035f;
    private final float[] depth=new float[WIDTH*HEIGHT];
    private final float[] qx=new float[4],qy=new float[4], edgeX=new float[4],edgeY=new float[4],edgeC=new float[4];
    private final Matrix4f matrix=new Matrix4f();
    private float moveX,moveY,moveW,eyeX,eyeY,eyeZ,move;
    private int attempts,filled;

    void begin(Matrix4f pv,float ex,float ey,float ez,float motion){
        matrix.set(pv);eyeX=ex;eyeY=ey;eyeZ=ez;move=motion;
        moveX=motion*norm(pv.m00(),pv.m10(),pv.m20());
        moveY=motion*norm(pv.m01(),pv.m11(),pv.m21());
        moveW=motion*norm(pv.m03(),pv.m13(),pv.m23());
        Arrays.fill(depth,Float.POSITIVE_INFINITY);attempts=filled=0;
    }
    private static float norm(float a,float b,float c){return (float)Math.sqrt(a*a+b*b+c*c);}
    private float clipX(float x,float y,float z){return matrix.m00()*x+matrix.m10()*y+matrix.m20()*z+matrix.m30();}
    private float clipY(float x,float y,float z){return matrix.m01()*x+matrix.m11()*y+matrix.m21()*z+matrix.m31();}
    private float clipW(float x,float y,float z){return matrix.m03()*x+matrix.m13()*y+matrix.m23()*z+matrix.m33();}
    boolean budget(){return attempts<FACE_BUDGET;}
    int filledTiles(){return filled;}

    void raster(long rect,float bx,float by,float bz){
        if(!budget())return;
        attempts++;
        int face=OccluderFaces.face(rect);
        float plane=OccluderFaces.plane(rect);
        float u0=OccluderFaces.u(rect)+EPS, v0=OccluderFaces.v(rect)+EPS;
        float u1=u0+OccluderFaces.width(rect)-2*EPS,v1=v0+OccluderFaces.height(rect)-2*EPS;
        float p=face<2?by+plane:face<4?bx+plane:bz+plane;
        float front=face==0?eyeY-p:face==1?p-eyeY:face==2?p-eyeX:face==3?eyeX-p:face==4?p-eyeZ:eyeZ-p;
        if(front<=move+EPS)return;
        float maxW=0,minX=Float.POSITIVE_INFINITY,maxX=-minX,minY=minX,maxY=maxX;
        float maxShiftX=0,maxShiftY=0;
        for(int i=0;i<4;i++){
            float u=i==0||i==3?u0:u1;
            float v=i<2?v0:v1;
            float x=face<2||face>=4?bx+u:p;
            float y=face<2?p:by+v;
            float z=face<2?bz+v:face<4?bz+u:p;
            float w=clipW(x,y,z);
            // A face crossing the near plane may be clipped; fail open.
            if(w<=moveW+.15f)return;
            maxW=Math.max(maxW,w);
            float nx=clipX(x,y,z)/w,ny=clipY(x,y,z)/w;
            float sx=(nx*.5f+.5f)*WIDTH,sy=(ny*.5f+.5f)*HEIGHT;
            qx[i]=sx;qy[i]=sy;
            minX=Math.min(minX,sx);maxX=Math.max(maxX,sx);
            minY=Math.min(minY,sy);maxY=Math.max(maxY,sy);
            // Bound motion of every projected vertex over the entire eye ball.
            maxShiftX=Math.max(maxShiftX,(moveX+Math.abs(nx)*moveW)/(w-moveW)*WIDTH*.5f);
            maxShiftY=Math.max(maxShiftY,(moveY+Math.abs(ny)*moveW)/(w-moveW)*HEIGHT*.5f);
        }
        float erosion=norm(maxShiftX,maxShiftY,0f)+.065f;
        int x0=Math.max(0,(int)Math.ceil(minX+erosion)),x1=Math.min(WIDTH-1,(int)Math.floor(maxX-erosion)-1);
        int y0=Math.max(0,(int)Math.ceil(minY+erosion)),y1=Math.min(HEIGHT-1,(int)Math.floor(maxY-erosion)-1);
        if(x0>x1||y0>y1)return;
        float area=(qx[1]-qx[0])*(qy[2]-qy[0])-(qy[1]-qy[0])*(qx[2]-qx[0]);
        if(!Float.isFinite(area)||Math.abs(area)<.01f)return;
        float sign=area>0?1f:-1f;
        // Inward edge inequalities, including full 1x1 tile and erosion.
        for(int i=0;i<4;i++){
            int j=(i+1)&3;
            float a=-(qy[j]-qy[i])*sign,b=(qx[j]-qx[i])*sign;
            float len=norm(a,b,0);
            if(len<.0001f)return;
            a/=len;b/=len;
            edgeX[i]=a;edgeY[i]=b;
            edgeC[i]=-a*qx[i]-b*qy[i]-erosion+Math.min(a,0)+Math.min(b,0);
        }
        float far=maxW+moveW+.06f;
        for(int y=y0;y<=y1;y++)for(int x=x0;x<=x1;x++){
            int at=y*WIDTH+x;
            if(depth[at]<=far)continue;
            boolean in=true;
            for(int i=0;i<4;i++)if(edgeX[i]*x+edgeY[i]*y+edgeC[i]<0){in=false;break;}
            if(in){if(Float.isInfinite(depth[at]))filled++;depth[at]=far;}
        }
    }
    boolean hidden(float x0,float y0,float z0,float x1,float y1,float z1){
        if(filled==0)return false;
        float minX=Float.POSITIVE_INFINITY,maxX=-minX,minY=minX,maxY=maxX,near=minX;
        for(int i=0;i<8;i++){
            float x=(i&1)==0?x0:x1,y=(i&2)==0?y0:y1,z=(i&4)==0?z0:z1;
            float w=clipW(x,y,z);
            if(w<=moveW+.15f)return false;
            near=Math.min(near,w-moveW-.06f);
            float nx=clipX(x,y,z)/w,ny=clipY(x,y,z)/w;
            float sx=(nx*.5f+.5f)*WIDTH,sy=(ny*.5f+.5f)*HEIGHT;
            float dx=(moveX+Math.abs(nx)*moveW)/(w-moveW)*WIDTH*.5f+.10f;
            float dy=(moveY+Math.abs(ny)*moveW)/(w-moveW)*HEIGHT*.5f+.10f;
            minX=Math.min(minX,sx-dx);maxX=Math.max(maxX,sx+dx);
            minY=Math.min(minY,sy-dy);maxY=Math.max(maxY,sy+dy);
        }
        // Guard-expanded frustum can include chunks beyond the anchor view.
        // Do not cull when any part is beyond the software raster.
        if(!(minX>=0&&minY>=0&&maxX<WIDTH&&maxY<HEIGHT))return false;
        for(int y=(int)minY;y<=(int)maxY;y++)
            for(int x=(int)minX;x<=(int)maxX;x++)
                if(depth[y*WIDTH+x]>=near)return false;
        return true;
    }
}
