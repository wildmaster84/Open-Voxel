package net.openvoxel.engine.net;

import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.item.Material;
import net.openvoxel.engine.nbt.NbtCompound;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * Wire encoding for ItemStack: i32 materialId (0 = empty slot), i32 count,
 * then the stack's NBT data compound. Unknown material ids are consumed and
 * decoded as empty — a client missing a modded item must not desync the
 * whole stream.
 */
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
        if (m == null) return null; // unknown item: bytes consumed, slot shown empty
        return new ItemStack(m, count, data);
    }
}
