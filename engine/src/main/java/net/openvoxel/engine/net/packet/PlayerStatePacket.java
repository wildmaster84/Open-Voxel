package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: another player's quantized position + pose flags.
public final class PlayerStatePacket extends Packet {

    public int entityId;
    public float x, y, z;
    public int yawWire;
    public int pitchWire;
    public int flags;

    @Override public int id() { return Protocol.PLAYER_STATE; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.i32(entityId).f32(x).f32(y).f32(z).u16(yawWire).i16(pitchWire).u8(flags);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        entityId = r.i32();
        x = r.f32(); y = r.f32(); z = r.f32();
        yawWire = r.u16();
        pitchWire = r.i16();
        flags = r.u8();
    }

    public double yawDegrees() { return Protocol.yawFromWire(yawWire); }
    public double pitchDegrees() { return Protocol.pitchFromWire(pitchWire); }
}
