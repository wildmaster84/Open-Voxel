package net.openvoxel.engine.world;

import java.util.Arrays;

/** Lossless 4-bit section lighting. Uniform sections share sixteen immutable
 * single-byte values; mixed sections allocate only their own 2048 bytes.
 * Writers are serialized by Chunk; readers take a volatile section snapshot.
 */
final class LightSections {
    private static final int CELLS = 4096, BYTES = CELLS / 2;
    private static final int COUNT = Chunk.HEIGHT / 16;
    private static final byte[][] UNIFORM = new byte[16][];
    static { for (int i=0;i<16;i++) UNIFORM[i]=new byte[]{(byte)i}; }
    private volatile byte[][] sections;
    private LightSections(byte[][] sections){this.sections=sections;}

    static int get(LightSections light,int cell){
        if(light==null)return 0;
        byte[] s=light.sections[cell>>>12];
        if(s.length==1)return s[0];
        int local=cell&(CELLS-1),b=s[local>>>1]&255;
        return (local&1)==0?b>>>4:b&15;
    }
    static LightSections set(LightSections light,int cell,int value){
        if(get(light,cell)==value)return light;
        if(light==null){
            byte[][] parts=new byte[COUNT][];
            Arrays.fill(parts,UNIFORM[0]);
            light=new LightSections(parts);
        }
        byte[][] parts=light.sections;
        int si=cell>>>12,local=cell&(CELLS-1);
        byte[] s=parts[si];
        if(s.length==1){
            byte[] mixed=new byte[BYTES];
            int n=s[0];
            if(n!=0)Arrays.fill(mixed,(byte)(n*17));
            s=mixed;
            parts=parts.clone();
            parts[si]=s;
        }
        int pos=local>>>1,b=s[pos]&255;
        s[pos]=(byte)((local&1)==0?(value<<4)|(b&15):(b&240)|value);
        light.sections=parts; // publish the changed nibble/section
        return light;
    }

    /** Unchanged light retains the exact previous instance. All-zero light
     * releases storage. Changed mixed sections are copied, not mutated. */
    static LightSections publish(LightSections old,byte[] working){
        if(working.length!=COUNT*CELLS)throw new IllegalArgumentException("light length");
        byte[][] before=old==null?null:old.sections;
        byte[][] after=null;
        boolean any=false;
        for(int si=0;si<COUNT;si++){
            int start=si*CELLS,first=working[start]&15;
            boolean uniform=true;
            for(int i=1;i<CELLS;i++)if((working[start+i]&15)!=first){uniform=false;break;}
            byte[] prev=before==null?UNIFORM[0]:before[si],next=prev;
            if(uniform){
                next=UNIFORM[first];
                any|=first!=0;
            }else{
                any=true;
                boolean equal=prev.length==BYTES;
                if(equal)for(int i=0;i<BYTES;i++){
                    int v=((working[start+i*2]&15)<<4)|(working[start+i*2+1]&15);
                    if((prev[i]&255)!=v){equal=false;break;}
                }
                if(!equal){
                    next=new byte[BYTES];
                    for(int i=0;i<BYTES;i++)next[i]=(byte)(((working[start+i*2]&15)<<4)|(working[start+i*2+1]&15));
                }
            }
            if(next!=prev){
                if(after==null){
                    after=before==null?new byte[COUNT][]:before.clone();
                    if(before==null)Arrays.fill(after,UNIFORM[0]);
                }
                after[si]=next;
            }
        }
        if(!any)return null;
        return after==null?old:new LightSections(after);
    }

    /** Payload bytes excluding shared constant arrays and object headers. */
    long payloadBytes(){
        long bytes=0;
        for(byte[] s:sections)if(s.length!=1)bytes+=s.length;
        return bytes;
    }
}
