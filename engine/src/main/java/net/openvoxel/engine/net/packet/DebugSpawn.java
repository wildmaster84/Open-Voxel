package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.entity.EntityType;
import net.openvoxel.engine.net.Protocol;

public final class DebugSpawn extends SpawnPayload {

    public float yaw;

    @Override public int typeId() { return EntityType.DEBUG.id; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.f32(yaw);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        yaw = r.f32();
    }
}
