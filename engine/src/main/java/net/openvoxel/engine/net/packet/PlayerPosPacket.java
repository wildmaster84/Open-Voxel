package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// C to S: periodic player state. Positions ride as f32 and angles as
// integer centidegrees (v15 quantization) - the shared helpers in
// Protocol keep encode and decode from drifting apart.
public final class PlayerPosPacket extends Packet {

    public float x, y, z;
    public int yawWire;
    public int pitchWire;
    public int poseFlags;

    @Override public int id() { return Protocol.PLAYER_POS; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.f32(x).f32(y).f32(z).u16(yawWire).i16(pitchWire).u8(poseFlags);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        x = r.f32(); y = r.f32(); z = r.f32();
        yawWire = r.u16();
        pitchWire = r.i16();
        poseFlags = r.u8();
    }

    public double yawDegrees() { return Protocol.yawFromWire(yawWire); }
    public double pitchDegrees() { return Protocol.pitchFromWire(pitchWire); }
}
