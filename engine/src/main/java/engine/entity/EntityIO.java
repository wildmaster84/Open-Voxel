package engine.entity;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Entity serialization. One length-prefixed record per entity so unknown
 * future types can be skipped without breaking the stream. Save ids come
 * from EntityType (append-only).
 */
public final class EntityIO {

    public static final int MAGIC = 0x4F564554; // 'OVET'
    public static final int VERSION = 1;

    private EntityIO() {}

    /** Serializes one entity (no length prefix — the caller frames records). */
    public static void write(DataOutputStream out, Entity e) throws IOException {
        out.writeInt(e.type.id);
        out.writeInt(e.entityId);
        out.writeFloat(e.position.x);
        out.writeFloat(e.position.y);
        out.writeFloat(e.position.z);
        out.writeFloat(e.yaw);
        out.writeFloat(e.pitch);
        out.writeFloat(e.health);
        out.writeFloat(e.maxHealth);
        out.writeBoolean(e.dead);
        if (e.type == EntityType.PLAYER) {
            PlayerEntity p = (PlayerEntity) e;
            out.writeUTF(p.uuid);
            out.writeUTF(p.username);
        }
    }

    /** Reads one entity record (payload AFTER the length prefix). Returns
     *  null for unknown type ids (forward-compat: records are skippable). */
    public static Entity read(DataInputStream in) throws IOException {
        int typeId = in.readInt();
        int entityId = in.readInt();
        float x = in.readFloat(), y = in.readFloat(), z = in.readFloat();
        float yaw = in.readFloat(), pitch = in.readFloat();
        float health = in.readFloat(), maxHealth = in.readFloat();
        boolean dead = in.readBoolean();
        Entity e;
        if (typeId == 0) { // PLAYER
            PlayerEntity p = new PlayerEntity();
            p.uuid = in.readUTF();
            p.username = in.readUTF();
            e = p;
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
