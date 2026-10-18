package net.openvoxel.engine.nbt;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Minimal NBT compound — the universal typed payload for item-stack data,
 * block entities and anything else needing self-describing persistence.
 * Tag ids follow MC's classic numbering (1=byte, 3=int, 4=long, 5=float,
 * 6=double, 7=byte[], 8=string, 9=list, 10=compound); short/int[]/long[]
 * are deliberately omitted. Values are one of: Byte, Integer, Long, Float,
 * Double, byte[], String, NbtList, NbtCompound.
 */
public final class NbtCompound {
    static final int T_END = 0, T_BYTE = 1, T_INT = 3, T_LONG = 4, T_FLOAT = 5,
            T_DOUBLE = 6, T_BYTE_ARRAY = 7, T_STRING = 8, T_LIST = 9, T_COMPOUND = 10;

    private final LinkedHashMap<String, Object> map = new LinkedHashMap<>();

    // ---- put (chainable) ----
    public NbtCompound putByte(String k, int v)     { map.put(k, (byte) v); return this; }
    public NbtCompound putInt(String k, int v)      { map.put(k, v); return this; }
    public NbtCompound putLong(String k, long v)    { map.put(k, v); return this; }
    public NbtCompound putFloat(String k, float v)  { map.put(k, v); return this; }
    public NbtCompound putDouble(String k, double v){ map.put(k, v); return this; }
    public NbtCompound putString(String k, String v){ map.put(k, v); return this; }
    public NbtCompound putByteArray(String k, byte[] v) { map.put(k, v); return this; }
    public NbtCompound putList(String k, NbtList v) { map.put(k, v); return this; }
    public NbtCompound putCompound(String k, NbtCompound v) { map.put(k, v); return this; }

    /** Deep-copies every entry from other into this compound. */
    public NbtCompound putAll(NbtCompound other) {
        if (other != null) for (Map.Entry<String, Object> e : other.map.entrySet())
            map.put(e.getKey(), deepCopy(e.getValue()));
        return this;
    }

    // ---- get (null-safe, defaulting) ----
    public boolean has(String k)            { return map.containsKey(k); }
    public Object remove(String k)          { return map.remove(k); }
    public boolean isEmpty()                { return map.isEmpty(); }
    public Set<String> keySet()             { return map.keySet(); }
    public int getInt(String k, int def)    { Object v = map.get(k); return v instanceof Number ? ((Number) v).intValue() : def; }
    public long getLong(String k, long def) { Object v = map.get(k); return v instanceof Number ? ((Number) v).longValue() : def; }
    public float getFloat(String k, float def) { Object v = map.get(k); return v instanceof Number ? ((Number) v).floatValue() : def; }
    public double getDouble(String k, double def) { Object v = map.get(k); return v instanceof Number ? ((Number) v).doubleValue() : def; }
    public String getString(String k)       { Object v = map.get(k); return v instanceof String ? (String) v : null; }
    public byte[] getByteArray(String k)    { Object v = map.get(k); return v instanceof byte[] ? (byte[]) v : null; }
    public NbtList getList(String k)        { Object v = map.get(k); return v instanceof NbtList ? (NbtList) v : null; }
    public NbtCompound getCompound(String k){ Object v = map.get(k); return v instanceof NbtCompound ? (NbtCompound) v : null; }

    /** Deep copy (lists, compounds and byte arrays cloned). */
    public NbtCompound copy() {
        NbtCompound c = new NbtCompound();
        for (Map.Entry<String, Object> e : map.entrySet()) c.map.put(e.getKey(), deepCopy(e.getValue()));
        return c;
    }

    static Object deepCopy(Object v) {
        if (v instanceof NbtCompound) return ((NbtCompound) v).copy();
        if (v instanceof NbtList)     return ((NbtList) v).copy();
        if (v instanceof byte[])      return ((byte[]) v).clone();
        return v;
    }

    /** Structural equality (byte arrays compared by content). */
    public boolean contentEquals(NbtCompound o) {
        if (o == null || !map.keySet().equals(o.map.keySet())) return false;
        for (Map.Entry<String, Object> e : map.entrySet())
            if (!valueEquals(e.getValue(), o.map.get(e.getKey()))) return false;
        return true;
    }

    static boolean valueEquals(Object a, Object b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a instanceof byte[] && b instanceof byte[])
            return java.util.Arrays.equals((byte[]) a, (byte[]) b);
        if (a instanceof NbtCompound && b instanceof NbtCompound)
            return ((NbtCompound) a).contentEquals((NbtCompound) b);
        if (a instanceof NbtList && b instanceof NbtList)
            return ((NbtList) a).contentEquals((NbtList) b);
        return a.equals(b);
    }

    // ---- binary IO ----

    public void write(DataOutput out) throws IOException {
        for (Map.Entry<String, Object> e : map.entrySet()) {
            out.writeByte(typeOf(e.getValue()));
            out.writeUTF(e.getKey());
            writeValue(out, e.getValue());
        }
        out.writeByte(T_END);
    }

    public static NbtCompound read(DataInput in) throws IOException {
        NbtCompound c = new NbtCompound();
        while (true) {
            int t = in.readByte() & 0xFF; // EOFException on truncation propagates
            if (t == T_END) return c;
            c.map.put(in.readUTF(), readValue(in, t));
        }
    }

    static int typeOf(Object v) {
        if (v instanceof Byte)        return T_BYTE;
        if (v instanceof Integer)     return T_INT;
        if (v instanceof Long)        return T_LONG;
        if (v instanceof Float)       return T_FLOAT;
        if (v instanceof Double)      return T_DOUBLE;
        if (v instanceof byte[])      return T_BYTE_ARRAY;
        if (v instanceof String)      return T_STRING;
        if (v instanceof NbtList)     return T_LIST;
        if (v instanceof NbtCompound) return T_COMPOUND;
        throw new IllegalArgumentException("not an NBT value: " + v);
    }

    static void writeValue(DataOutput out, Object v) throws IOException {
        switch (typeOf(v)) {
            case T_BYTE:       out.writeByte((Byte) v); break;
            case T_INT:        out.writeInt((Integer) v); break;
            case T_LONG:       out.writeLong((Long) v); break;
            case T_FLOAT:      out.writeFloat((Float) v); break;
            case T_DOUBLE:     out.writeDouble((Double) v); break;
            case T_BYTE_ARRAY: out.writeInt(((byte[]) v).length); out.write((byte[]) v); break;
            case T_STRING:     out.writeUTF((String) v); break;
            case T_LIST:       ((NbtList) v).write(out); break;
            case T_COMPOUND:   ((NbtCompound) v).write(out); break;
            default: throw new IOException("bad tag");
        }
    }

    static Object readValue(DataInput in, int t) throws IOException {
        switch (t) {
            case T_BYTE:       return in.readByte();
            case T_INT:        return in.readInt();
            case T_LONG:       return in.readLong();
            case T_FLOAT:      return in.readFloat();
            case T_DOUBLE:     return in.readDouble();
            case T_BYTE_ARRAY: { byte[] b = new byte[in.readInt()]; in.readFully(b); return b; }
            case T_STRING:     return in.readUTF();
            case T_LIST:       return NbtList.read(in);
            case T_COMPOUND:   return NbtCompound.read(in);
            default: throw new IOException("unknown NBT tag " + t);
        }
    }
}
