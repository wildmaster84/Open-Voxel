package net.openvoxel.engine.gfx;

import org.lwjgl.system.MemoryUtil;
import java.nio.ByteBuffer;

/** Builds small, layer-local block mip chains once at upload. Alpha-weighted
 * RGB avoids dark halos from transparent texels. No per-frame work. */
final class BlockMipmaps {
    static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("openvoxel.blockMipmaps", "true"));
    static final float ANISOTROPY = Math.max(1, Math.min(16, Integer.getInteger("openvoxel.blockAnisotropy", 4)));
    static final float BIAS = boundedFloat("openvoxel.blockMipBias", -0.25f, -1.0f, 0.5f);

    private BlockMipmaps() {}
    static float boundedFloat(String name, float def, float min, float max) {
        try {
            float value = Float.parseFloat(System.getProperty(name, Float.toString(def)));
            return Float.isFinite(value) ? Math.max(min, Math.min(max, value)) : def;
        } catch (NumberFormatException e) { return def; }
    }
    static int levels(int w, int h) {
        return ENABLED ? 32 - Integer.numberOfLeadingZeros(Math.max(w,h)) : 1;
    }
    static int bytes(int w, int h, int levels) {
        int size = 0;
        for (int i=0; i<levels; i++) {
            size = Math.addExact(size, Math.multiplyExact(Math.multiplyExact(w,h),4));
            w=Math.max(1,w>>1); h=Math.max(1,h>>1);
        }
        return size;
    }
    /** Caller owns result; incoming buffer position and limit never change. */
    static ByteBuffer build(ByteBuffer source, int w, int h, int levels) {
        int base=bytes(w,h,1);
        if (source.remaining()<base) throw new IllegalArgumentException("Incomplete texture layer");
        ByteBuffer chain=MemoryUtil.memAlloc(bytes(w,h,levels));
        try {
            ByteBuffer input=source.duplicate();
            input.limit(input.position()+base);
            chain.put(input);
            int offset=0;
            for(int level=1;level<levels;level++){
                int nw=Math.max(1,w>>1), nh=Math.max(1,h>>1);
                for(int y=0;y<nh;y++)for(int x=0;x<nw;x++){
                    long alpha=0,r=0,g=0,b=0;
                    int x0=x*w/nw,x1=(x+1)*w/nw,y0=y*h/nh,y1=(y+1)*h/nh;
                    int count=(x1-x0)*(y1-y0);
                    for(int sy=y0;sy<y1;sy++)for(int sx=x0;sx<x1;sx++){
                        int p=offset+(sy*w+sx)*4;
                        int a=chain.get(p+3)&255;
                        alpha+=a; r+=(chain.get(p)&255)*a;
                        g+=(chain.get(p+1)&255)*a; b+=(chain.get(p+2)&255)*a;
                    }
                    chain.put((byte)(alpha==0?0:(r+alpha/2)/alpha));
                    chain.put((byte)(alpha==0?0:(g+alpha/2)/alpha));
                    chain.put((byte)(alpha==0?0:(b+alpha/2)/alpha));
                    chain.put((byte)((alpha+count/2)/count));
                }
                offset+=w*h*4; w=nw; h=nh;
            }
            return chain.flip();
        } catch (RuntimeException | Error e) {
            MemoryUtil.memFree(chain); throw e;
        }
    }
}
