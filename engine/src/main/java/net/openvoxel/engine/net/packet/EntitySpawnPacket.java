package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: an entity appeared. The header is shared by every entity kind;
// the type-specific tail lives in a SpawnPayload subclass picked by the
// type byte, so no caller writes an if-chain over entity types.
public final class EntitySpawnPacket extends Packet {

    public int entityId;
    public double x, y, z;
    public double vx, vy, vz;
    // Null when the type byte was unknown (spawn is then dropped).
    public SpawnPayload payload;

    @Override public int id() { return Protocol.ENTITY_SPAWN; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        if (payload == null) throw new IOException("ENTITY_SPAWN without a payload");
        w.i32(entityId).u8(payload.typeId())
         .f64(x).f64(y).f64(z)
         .f64(vx).f64(vy).f64(vz);
        payload.write(w);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        entityId = r.i32();
        int type = r.u8();
        x = r.f64(); y = r.f64(); z = r.f64();
        vx = r.f64(); vy = r.f64(); vz = r.f64();
        payload = SpawnPayload.forType(type);
        if (payload != null) payload.read(r);
    }
}
