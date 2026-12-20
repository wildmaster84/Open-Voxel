package net.openvoxel.engine.entity;

import java.io.EOFException;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.nbt.NbtCompound;

public final class EntityIO {

    public static final int MAGIC = 0x4F564554; // 'OVET'
    public static final int VERSION = 2;

    private EntityIO() {}

    public static void write(DataOutputStream out, Entity e) throws IOException {
        out.writeInt(e.type.id);
        out.writeInt(e.entityId);
        out.writeDouble(e.position.x);
        out.writeDouble(e.position.y);
        out.writeDouble(e.position.z);
        out.writeFloat(e.yaw);
        out.writeFloat(e.pitch);
        out.writeFloat(e.health);
        out.writeFloat(e.maxHealth);
        out.writeBoolean(e.dead);
        if (e.type == EntityType.PLAYER) {
            PlayerEntity p = (PlayerEntity) e;
            out.writeUTF(p.uuid);
            out.writeUTF(p.username);
            p.inventory().toNbt().write(out);
            writeHand(out, p.mainHand());
            writeHand(out, p.offHand());
            out.writeByte(p.gameMode);
        }
        if (e.type == EntityType.ITEM) {
            ItemEntity it = (ItemEntity) e;
            it.stack().toNbt().write(out);
            out.writeInt(it.age);
            out.writeInt(it.pickupDelay);
            out.writeBoolean(it.landed);
        }
    }

    private static void writeHand(DataOutputStream out, ItemStack stack) throws IOException {
        out.writeBoolean(stack != null);
        if (stack != null) stack.toNbt().write(out);
    }

    private static ItemStack readHand(DataInputStream in) throws IOException {
        return in.readBoolean() ? ItemStack.fromNbt(NbtCompound.read(in)) : null;
    }

    public static Entity read(DataInputStream in) throws IOException {
        int typeId = in.readInt();
        int entityId = in.readInt();
        double x = in.readDouble(), y = in.readDouble(), z = in.readDouble();
        float yaw = in.readFloat(), pitch = in.readFloat();
        float health = in.readFloat(), maxHealth = in.readFloat();
        boolean dead = in.readBoolean();
        Entity e;
        if (typeId == EntityType.PLAYER.id) {
            PlayerEntity p = new PlayerEntity();
            p.uuid = in.readUTF();
            p.username = in.readUTF();
            try {
                p.inventory().fromNbt(NbtCompound.read(in));
                p.setMainHand(readHand(in));
                p.setOffHand(readHand(in));
            } catch (EOFException preInventoryRecord) {

            }
            try {
                p.gameMode = in.readUnsignedByte();
            } catch (EOFException preGameModeRecord) {

            }
            e = p;
        } else if (typeId == EntityType.ITEM.id) {
            ItemStack stack = ItemStack.fromNbt(NbtCompound.read(in));
            if (stack == null) return null;
            ItemEntity it = new ItemEntity(stack);
            it.age = in.readInt();
            it.pickupDelay = in.readInt();
            it.landed = in.readBoolean();
            e = it;
        } else if (typeId == EntityType.DEBUG.id) {
            e = new DebugEntity();
        } else {
            return null;
        }
        e.entityId = entityId;
        e.position.set(x, y, z);
        e.yaw = yaw; e.pitch = pitch;
        e.health = health; e.maxHealth = maxHealth;
        e.dead = dead;
        return e;
    }
}
