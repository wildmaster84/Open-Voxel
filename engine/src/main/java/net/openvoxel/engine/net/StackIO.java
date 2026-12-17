package net.openvoxel.engine.net;

import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.item.Material;
import net.openvoxel.engine.nbt.NbtCompound;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

public final class StackIO {
    private StackIO() {}

    public static void write(DataOutput out, ItemStack stack) throws IOException {
        if (stack == null) {
            out.writeInt(0);
            return;
        }
        out.writeInt(stack.material().id());
        out.writeInt(stack.count());
        stack.data().write(out);
    }

    public static ItemStack read(DataInput in) throws IOException {
        int id = in.readInt();
        if (id == 0) return null;
        int count = in.readInt();
        Material m = Material.byId(id);
        NbtCompound data = NbtCompound.read(in);
        if (m == null) return null;
        return new ItemStack(m, count, data);
    }
}
