package net.openvoxel.engine.rendering;

import org.joml.Matrix4f;
import org.joml.Vector4f;

/** Conservative visibility reuse over a little eye motion and rotation.
 * A rotation's operator norm is bounded by its Frobenius norm. Enlarge
 * every anchor AABB by the maximum possible translation plus that norm
 * times its farthest distance from the anchor eye. The true view still
 * clips primitives normally; no chunk entering the new frustum is lost. */
final class VisibilityGuard {
    static final float MOVE = 0.75f, ROTATION = 0.045f;
    private final Matrix4f projection = new Matrix4f(), view = new Matrix4f();
    private final Vector4f[] planes = new Vector4f[6];
    VisibilityGuard(){for(int i=0;i<planes.length;i++)planes[i]=new Vector4f();}
    private double x,y,z;
    private float ex,ey,ez;
    private int cx,cz,radius;
    private boolean ready;

    boolean canReuse(Matrix4f p,Matrix4f v,double eyeX,double eyeY,double eyeZ,int cx,int cz,int radius) {
        if (!ready || this.cx!=cx || this.cz!=cz || this.radius!=radius || !projection.equals(p)) return false;
        double dx=eyeX-x,dy=eyeY-y,dz=eyeZ-z;
        if(dx*dx+dy*dy+dz*dz>MOVE*MOVE) return false;
        float a=v.m00()-view.m00(),b=v.m01()-view.m01(),c=v.m02()-view.m02();
        float d=v.m10()-view.m10(),e=v.m11()-view.m11(),f=v.m12()-view.m12();
        float g=v.m20()-view.m20(),h=v.m21()-view.m21(),i=v.m22()-view.m22();
        return a*a+b*b+c*c+d*d+e*e+f*f+g*g+h*h+i*i<=ROTATION*ROTATION;
    }
    void set(Matrix4f p,Matrix4f v,Matrix4f pv,double eyeX,double eyeY,double eyeZ,
             float relativeEyeX,float relativeEyeY,float relativeEyeZ,int cx,int cz,int radius) {
        projection.set(p);view.set(v);
        for(int i=0;i<planes.length;i++)pv.frustumPlane(i,planes[i]);
        x=eyeX;y=eyeY;z=eyeZ;ex=relativeEyeX;ey=relativeEyeY;ez=relativeEyeZ;
        this.cx=cx;this.cz=cz;this.radius=radius;ready=true;
    }
    boolean test(float x0,float y0,float z0,float x1,float y1,float z1) {
        float dx=Math.max(Math.abs(x0-ex),Math.abs(x1-ex));
        float dy=Math.max(Math.abs(y0-ey),Math.abs(y1-ey));
        float dz=Math.max(Math.abs(z0-ez),Math.abs(z1-ez));
        float pad=MOVE+ROTATION*(float)Math.sqrt(dx*dx+dy*dy+dz*dz)+0.05f;
        // Plane normals are unit length. Testing the positive AABB vertex
        // with a spherical margin avoids over-inflating every axis.
        for(Vector4f p:planes){
            float d=p.x*(p.x>=0?x1:x0)+p.y*(p.y>=0?y1:y0)+p.z*(p.z>=0?z1:z0)+p.w;
            if(d < -pad)return false;
        }
        return true;
    }
    void reset(){ready=false;}
}
