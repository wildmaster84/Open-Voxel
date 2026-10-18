package net.openvoxel.engine.nbt;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Homogeneous NBT list — all elements share one tag type, fixed by the
 * first add (MC NBT semantics). See NbtCompound for the value universe.
 */
public final class NbtList {
    private final List<Object> values = new ArrayList<>();
    private int elementType = NbtCompound.T_END;

    public NbtList add(String v)      { check(NbtCompound.T_STRING);   values.add(v); return this; }
    public NbtList add(int v)         { check(NbtCompound.T_INT);      values.add(v); return this; }
    public NbtList add(long v)        { check(NbtCompound.T_LONG);     values.add(v); return this; }
    public NbtList add(float v)       { check(NbtCompound.T_FLOAT);    values.add(v); return this; }
    public NbtList add(double v)      { check(NbtCompound.T_DOUBLE);   values.add(v); return this; }
    public NbtList add(NbtCompound v) { check(NbtCompound.T_COMPOUND); values.add(v); return this; }

    private void check(int t) {
        if (elementType == NbtCompound.T_END) elementType = t;
        else if (elementType != t)
            throw new IllegalArgumentException("NbtList is homogeneous; already holds tag " + elementType);
    }

    public int size()      { return values.size(); }
    public boolean isEmpty() { return values.isEmpty(); }

    public String getString(int i)       { Object v = values.get(i); return v instanceof String ? (String) v : null; }
    public int getInt(int i)             { Object v = values.get(i); return v instanceof Number ? ((Number) v).intValue() : 0; }
    public NbtCompound getCompound(int i){ Object v = values.get(i); return v instanceof NbtCompound ? (NbtCompound) v : null; }

    /** All elements as strings (null for non-string elements). */
    public List<String> asStrings() {
        List<String> out = new ArrayList<>(values.size());
        for (Object v : values) out.add(v instanceof String ? (String) v : null);
        return out;
    }

    public NbtList copy() {
        NbtList l = new NbtList();
        l.elementType = elementType;
        for (Object v : values) l.values.add(NbtCompound.deepCopy(v));
        return l;
    }

    public boolean contentEquals(NbtList o) {
        if (o == null || values.size() != o.values.size()) return false;
        for (int i = 0; i < values.size(); i++)
            if (!NbtCompound.valueEquals(values.get(i), o.values.get(i))) return false;
        return true;
    }

    void write(DataOutput out) throws IOException {
        out.writeByte(elementType);
        out.writeInt(values.size());
        for (Object v : values) NbtCompound.writeValue(out, v);
    }

    static NbtList read(DataInput in) throws IOException {
        int t = in.readByte() & 0xFF;
        int n = in.readInt();
        if (n < 0 || n > 1_000_000) throw new IOException("NbtList size out of range: " + n);
        NbtList l = new NbtList();
        l.elementType = t;
        for (int i = 0; i < n; i++) l.values.add(NbtCompound.readValue(in, t));
        return l;
    }
}
