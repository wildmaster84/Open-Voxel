package net.openvoxel.engine.world;

import java.util.*;

import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.Block;

final class BlockSectionStorage {
    static final int SX = 16, SY = 16, SZ = 16, COUNT = SX * SY * SZ;
    private static final int MIN_BITS = 1;
    private static final int DIRECT_BITS = 64;
    private static final long[] EMPTY_INVERSE = new long[0];
	private volatile View view;
    // Only unusual, large palettes need a boxed lookup map, and only on edit.
    private Map<Long,Integer> editLookup;
    private static final ThreadLocal<int[]> BULK_INDICES=ThreadLocal.withInitial(()->new int[COUNT]);
    private static final ThreadLocal<long[]> BULK_PALETTE=ThreadLocal.withInitial(()->new long[COUNT]);

    private static final class View {
        final int bitsPerBlock;
        final int entriesPerLong;
        final long valueMask;
        final boolean direct;
        final long[] data;
        final long[] inverse;

        View(int bitsPerBlock, int entriesPerLong, long valueMask,
             boolean direct, long[] data, long[] inverse) {
            this.bitsPerBlock = bitsPerBlock;
            this.entriesPerLong = entriesPerLong;
            this.valueMask = valueMask;
            this.direct = direct;
            this.data = data;
            this.inverse = inverse;
        }
    }

    private static final long[] EMPTY_DATA = new long[0];
    private static final View AIR_VIEW = uniform(0L);
    private static View uniform(long id){
        return new View(0,0,0L,false,EMPTY_DATA,new long[]{id});
    }
    BlockSectionStorage(){view=AIR_VIEW;}
    BlockSectionStorage(boolean skipInit){view=AIR_VIEW;}

    private static int idx(int x, int y, int z) {
        return (y * SZ + z) * SX + x;
    }

    private static void checkLocal(int x, int y, int z) {
        if ((x | y | z) < 0 || x >= SX || y >= SY || z >= SZ) {
            throw new IndexOutOfBoundsException("Local out of range x=" + x + " y=" + y + " z=" + z);
        }
    }

    long getId(int x, int y, int z) {
        checkLocal(x, y, z);
        View v = view;
        long index = readIndex(v, idx(x, y, z));
        return v.direct ? index : v.inverse[(int) index];
    }

    boolean mayContainBlocks() {
        View v = view;
        // Palette retains removed values, so this can overestimate but never
        // incorrectly discard a non-empty section. Direct storage is unknown.
        return v.direct || v.inverse.length != 1 || v.inverse[0] != 0L;
    }

    boolean possibleEmission() {
        View v = view;
        if (v.direct) return true;
        for (int i = 0; i < v.inverse.length; i++) {
            if (BlockRegistry.byId(BlockState.typeId(v.inverse[i])).lightEmission() > 0)
                return true;
        }
        return false;
    }

    void setId(int x,int y,int z,long id){
        checkLocal(x,y,z);
        setIdUncheckedIndex(idx(x,y,z),id);
    }

    void fillColumn(int x, int z, int y0, int y1, long id) {
        if (y0 < 0) y0 = 0;
        if (y1 >= SY) y1 = SY - 1;
        if (y0 > y1) return;

        int linear = idx(x, y0, z);
        final int step = SX * SZ;

        for (int y = y0; y <= y1; y++) {
            setIdUncheckedIndex(linear, id);
            linear += step;
        }
    }

    void setIdUncheckedIndex(int linearIndex,long id){
        if(id<0)throw new IllegalArgumentException("Negative block state: "+id);
        synchronized(this){
            View v=view;
            if(v.direct){writeIndex(v,linearIndex,id);return;}
            int got=findIdLocked(v,id);
            if(got>=0){
                if(v.bitsPerBlock!=0)writeIndex(v,linearIndex,got);
                return;
            }
            long index=internLocked(id);
            writeIndex(view,linearIndex,index);
        }
    }

    private int findIdLocked(View v,long id){
        if(v.inverse.length<32){
            for(int i=0;i<v.inverse.length;i++)if(v.inverse[i]==id)return i;
            return -1;
        }
        if(editLookup==null){
            editLookup=new HashMap<>(v.inverse.length*2);
            for(int i=0;i<v.inverse.length;i++)editLookup.put(v.inverse[i],i);
        }
        Integer i=editLookup.get(id);
        return i==null?-1:i;
    }

    void setAll(long[] secStates){
        long first=secStates[0];
        if(first<0)throw new IllegalArgumentException("Negative block state");
        int i=1;
        while(i<COUNT&&secStates[i]==first)i++;
        if(i==COUNT){
            synchronized(this){editLookup=null;view=first==0L?AIR_VIEW:uniform(first);}
            return;
        }
        long[] distinct=BULK_PALETTE.get();
        int[] indices=BULK_INDICES.get();
        Map<Long,Integer> lookup=null;
        int n=0;
        for(i=0;i<COUNT;i++){
            long id=secStates[i];
            if(id<0)throw new IllegalArgumentException("Negative block state");
            int d;
            if(lookup!=null){Integer got=lookup.get(id);d=got==null?n:got;}
            else{
                d=0;
                while(d<n&&distinct[d]!=id)d++;
            }
            if(d==n){
                distinct[n++]=id;
                if(lookup!=null)lookup.put(id,d);
                else if(n==32){
                    lookup=new HashMap<>(64);
                    for(int j=0;j<n;j++)lookup.put(distinct[j],j);
                }
            }
            indices[i]=d;
        }
        int bits=Math.max(MIN_BITS,ceilLog2(n)),epl=64/bits;
        View next=new View(bits,epl,(1L<<bits)-1,false,new long[(COUNT+epl-1)/epl],Arrays.copyOf(distinct,n));
        for(i=0;i<COUNT;i++)writeIndex(next,i,indices[i]);
        synchronized(this){editLookup=null;view=next;}
    }

    private long internLocked(long id){
        View v=view;
        int next=v.inverse.length;
        long[] invSnap=Arrays.copyOf(v.inverse,next+1);
        invSnap[next]=id;
        int needBits=Math.max(MIN_BITS,ceilLog2(invSnap.length));
        if(next>=COUNT){switchToDirectLocked();return id;}
        if(editLookup!=null)editLookup.put(id,next);
        if(needBits>v.bitsPerBlock)resizeBitsLocked(needBits,invSnap);
        else view=new View(v.bitsPerBlock,v.entriesPerLong,v.valueMask,false,v.data,invSnap);
        return next;
    }

    private void resizeBitsLocked(int newBits, long[] invSnap) {
        View v = view;
        if (newBits == v.bitsPerBlock) return;

        int newEntries = Math.max(1, 64 / newBits);
        long newMask = (newBits == 64) ? ~0L : ((1L << newBits) - 1L);
        long[] newData = new long[(COUNT + newEntries - 1) / newEntries];

        for (int i = 0; i < COUNT; i++) {
            long val = readIndex(v,i);
            int newWord = i / newEntries;
            int newOffset = (i % newEntries) * newBits;
            newData[newWord] |= val << newOffset;
        }
        view = new View(newBits, newEntries, newMask, false, newData, invSnap);
    }

    private void switchToDirectLocked() {
        View v = view;
        long[] newData = new long[COUNT];
        for (int i = 0; i < COUNT; i++) {
            long val = readIndex(v,i);
            newData[i] = v.direct ? val : v.inverse[(int) val];
        }
        editLookup=null;
        view = new View(DIRECT_BITS, 1, ~0L, true, newData, EMPTY_INVERSE);
    }

    private static long readIndex(View v, int i) {
        if(v.bitsPerBlock==0)return 0L;
        int word = i / v.entriesPerLong;
        int offset = (i % v.entriesPerLong) * v.bitsPerBlock;
        return (v.data[word] >>> offset) & v.valueMask;
    }

    private static void writeIndex(View v, int i, long value) {
        int word = i / v.entriesPerLong;
        int offset = (i % v.entriesPerLong) * v.bitsPerBlock;
        long mask = ~(v.valueMask << offset);
        v.data[word] = (v.data[word] & mask) | ((value & v.valueMask) << offset);
    }

    private static int ceilLog2(int n) {
        if (n <= 1) return 1;
        return 32 - Integer.numberOfLeadingZeros(n - 1);
    }
	
    private static void writeShortLE(byte[] arr, int pos, int v) {
        arr[pos    ] = (byte) (v       & 0xFF);
        arr[pos + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    private static void writeIntLE(byte[] arr, int pos, int v) {
        arr[pos    ] = (byte) (v        & 0xFF);
        arr[pos + 1] = (byte) ((v >>>  8) & 0xFF);
        arr[pos + 2] = (byte) ((v >>> 16) & 0xFF);
        arr[pos + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static void writeLongLE(byte[] arr, int pos, long v) {
        arr[pos    ] = (byte) (v        & 0xFFL);
        arr[pos + 1] = (byte) ((v >>>  8) & 0xFFL);
        arr[pos + 2] = (byte) ((v >>> 16) & 0xFFL);
        arr[pos + 3] = (byte) ((v >>> 24) & 0xFFL);
        arr[pos + 4] = (byte) ((v >>> 32) & 0xFFL);
        arr[pos + 5] = (byte) ((v >>> 40) & 0xFFL);
        arr[pos + 6] = (byte) ((v >>> 48) & 0xFFL);
        arr[pos + 7] = (byte) ((v >>> 56) & 0xFFL);
    }

    byte[] serialize() {
        View v = view;
        // Uniform storage is in-memory only. Emit the established v3
        // palette layout, including zero index words for older readers.
        if(v.bitsPerBlock==0)v=new View(4,16,15,false,new long[COUNT/16],v.inverse);
        int palSize = v.direct ? 0 : v.inverse.length;
        int len = v.data.length;

        int capacity =
                1 + // version
                1 + // direct
                1 + // bitsPerBlock
                2 + // palette size
                palSize * 8 +
                4 + // data length
                len * 8;

        byte[] out = new byte[capacity];
        int pos = 0;

        out[pos++] = (byte) SECTION_VERSION_CURRENT;
        out[pos++] = (byte) (v.direct ? 1 : 0);
        out[pos++] = (byte) v.bitsPerBlock;

        writeShortLE(out, pos, palSize);
        pos += 2;

        for (int i = 0; i < palSize; i++) {
            long id = v.inverse[i];
            writeLongLE(out, pos, id);
            pos += 8;
        }

        writeIntLE(out, pos, len);
        pos += 4;

        for (int i = 0; i < len; i++) {
            writeLongLE(out, pos, v.data[i]);
            pos += 8;
        }

        return out;
    }

    private static int readShortLE(byte[] arr, int pos) {
        return (arr[pos] & 0xFF) | ((arr[pos + 1] & 0xFF) << 8);
    }

    private static int readIntLE(byte[] arr, int pos) {
        return (arr[pos] & 0xFF)
             | ((arr[pos + 1] & 0xFF) << 8)
             | ((arr[pos + 2] & 0xFF) << 16)
             | ((arr[pos + 3] & 0xFF) << 24);
    }

    private static long readLongLE(byte[] arr, int pos) {
        return ((long)arr[pos]       & 0xFFL)
             | (((long)arr[pos + 1] & 0xFFL) << 8)
             | (((long)arr[pos + 2] & 0xFFL) << 16)
             | (((long)arr[pos + 3] & 0xFFL) << 24)
             | (((long)arr[pos + 4] & 0xFFL) << 32)
             | (((long)arr[pos + 5] & 0xFFL) << 40)
             | (((long)arr[pos + 6] & 0xFFL) << 48)
             | (((long)arr[pos + 7] & 0xFFL) << 56);
    }
	
    long payloadBytes(){View v=view;return (long)(v.data.length+v.inverse.length)*8;}
    static final int SECTION_VERSION_CURRENT = 3;

    @FunctionalInterface
    private interface SectionDecoder {
        BlockSectionStorage decode(byte[] arr);
    }

    private static final java.util.Map<Integer, SectionDecoder> DECODERS = new java.util.HashMap<>();
    static {
        DECODERS.put(1, BlockSectionStorage::decodeV1); // overloaded-bit layout
        DECODERS.put(2, BlockSectionStorage::decodeV2); // 32-bit states
        DECODERS.put(3, BlockSectionStorage::decodeV3); // 64-bit states (current)
    }

    static int peekVersion(byte[] arr) {
        int v = arr[0] & 0xFF;
        if (!DECODERS.containsKey(v))
            throw new IllegalArgumentException("Unsupported BlockSectionStorage version: " + v);
        return v;
    }

    static BlockSectionStorage deserialize(byte[] arr) {
        int version = peekVersion(arr);
        return DECODERS.get(version).decode(arr);
    }

    private static BlockSectionStorage decodeV1(byte[] arr) {
        return decodeLegacy(arr, 1);
    }

    private static BlockSectionStorage decodeV2(byte[] arr) {
        return decodeLegacy(arr, 2);
    }

    private static BlockSectionStorage decodeLegacy(byte[] arr, final int version) {
        int pos = 0;
        pos++;

        boolean direct = arr[pos++] != 0;
        int bits = arr[pos++] & 0xFF;

        int palSize = readShortLE(arr, pos);
        pos += 2;

        BlockSectionStorage s = new BlockSectionStorage(true);

        long[] invSnap = new long[palSize];
        for (int i = 0; i < palSize; i++) {
            long id = readIntLE(arr, pos) & 0xFFFFFFFFL;
            pos += 4;
            id = (version == 1) ? BlockState.migrateV1((int) id) : BlockState.fromV2((int) id);
            invSnap[i] = id;
        }

        int dataLen = readIntLE(arr, pos);
        pos += 4;

        int maxLongs = (int) Math.ceil((double) COUNT / Math.max(1, 64 / Math.max(1, bits)));
        if (palSize < 0 || palSize > (1 << Math.min(bits, 16))
                || dataLen < 0 || dataLen > maxLongs
                || pos + 8L * dataLen > arr.length) {
            throw new IllegalArgumentException("Corrupt section data: palSize=" + palSize
                    + " bits=" + bits + " dataLen=" + dataLen + " (max " + maxLongs + ")");
        }

        long[] data = new long[dataLen];
        for (int i = 0; i < dataLen; i++) {
            data[i] = readLongLE(arr, pos);
            pos += 8;
        }

        if(!direct&&invSnap.length==1)s.view=invSnap[0]==0?AIR_VIEW:uniform(invSnap[0]);
        else s.view = new View(bits, Math.max(1, 64 / bits),
                (bits == 64) ? ~0L : ((1L << bits) - 1L),
                direct, data, direct ? EMPTY_INVERSE : invSnap);
        return s;
    }

    private static BlockSectionStorage decodeV3(byte[] arr) {
        int pos = 0;
        pos++;

        boolean direct = arr[pos++] != 0;
        int bits = arr[pos++] & 0xFF;

        int palSize = readShortLE(arr, pos);
        pos += 2;

        BlockSectionStorage s = new BlockSectionStorage(true);

        long[] invSnap = new long[palSize];
        for (int i = 0; i < palSize; i++) {
            long id = readLongLE(arr, pos);
            pos += 8;
            invSnap[i] = id;
        }

        int dataLen = readIntLE(arr, pos);
        pos += 4;

        int maxLongs = (int) Math.ceil((double) COUNT / Math.max(1, 64 / Math.max(1, bits)));
        if (palSize < 0 || palSize > (1 << Math.min(bits, 16))
                || dataLen < 0 || dataLen > maxLongs
                || pos + 8L * dataLen > arr.length) {
            throw new IllegalArgumentException("Corrupt section data: palSize=" + palSize
                    + " bits=" + bits + " dataLen=" + dataLen + " (max " + maxLongs + ")");
        }

        long[] data = new long[dataLen];
        for (int i = 0; i < dataLen; i++) {
            data[i] = readLongLE(arr, pos);
            pos += 8;
        }

        if(!direct&&invSnap.length==1)s.view=invSnap[0]==0?AIR_VIEW:uniform(invSnap[0]);
        else s.view = new View(bits, Math.max(1, 64 / bits),
                (bits == 64) ? ~0L : ((1L << bits) - 1L),
                direct, data, direct ? EMPTY_INVERSE : invSnap);
        return s;
    }

}