package net.openvoxel.engine.entity;

import java.io.EOFException;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.nbt.NbtCompound;

/**
 * Entity serialization. One length-prefixed record per entity so unknown
 * future types can be skipped without breaking the stream. Save ids come
 * from EntityType (append-only).
 */
public final class EntityIO {

    public static final int MAGIC = 0x4F564554; // 'OVET'
    // v2: positions are f64 (infinite world). v1 files are rejected on load.
    // Player records now TRAIL inventory + hand stacks (NBT). Records are
    // length-framed by the caller, so older readers skip the new bytes and
    // newer readers treat EOF as "empty inventory" — no version bump.
    public static final int VERSION = 2;

    private EntityIO() {}

    /** Serializes one entity (no length prefix — the caller frames records). */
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
            // Game mode trails the hands (EOF-tolerant read): records
            // written before gamemode existed load as the field default.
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

    /** Reads one entity record (payload AFTER the length prefix). Returns
     *  null for unknown type ids (forward-compat: records are skippable). */
    public static Entity read(DataInputStream in) throws IOException {
        int typeId = in.readInt();
        int entityId = in.readInt();
        double x = in.readDouble(), y = in.readDouble(), z = in.readDouble();
        float yaw = in.readFloat(), pitch = in.readFloat();
        float health = in.readFloat(), maxHealth = in.readFloat();
        boolean dead = in.readBoolean();
        Entity e;
        if (typeId == 0) { // PLAYER
            PlayerEntity p = new PlayerEntity();
            p.uuid = in.readUTF();
            p.username = in.readUTF();
            try {
                p.inventory().fromNbt(NbtCompound.read(in));
                p.setMainHand(readHand(in));
                p.setOffHand(readHand(in));
            } catch (EOFException preInventoryRecord) {
                // Record written before inventories existed: empty hands.
            }
            try {
                p.gameMode = in.readUnsignedByte();
            } catch (EOFException preGameModeRecord) {
                // Record written before gamemode existed: keep default.
            }
            e = p;
        } else if (typeId == 2) { // ITEM
            ItemStack stack = ItemStack.fromNbt(NbtCompound.read(in));
            if (stack == null) return null; // unknown material — drop the record
            ItemEntity it = new ItemEntity(stack);
            it.age = in.readInt();
            it.pickupDelay = in.readInt();
            it.landed = in.readBoolean();
            e = it;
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
