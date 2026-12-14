package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: a plugin-driven particle burst. Rendered by the particle engine
// on the render thread - the handler hops threads, this class does not.
public final class ParticlePacket extends Packet {

    public String style = "";
    public double x, y, z;
    public int count;
    public int color;
    public float vx, vy, vz;
    public float sizeScale = 1f;

    @Override public int id() { return Protocol.PARTICLE; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.utf(style).f64(x).f64(y).f64(z).u16(count).i32(color)
         .f32(vx).f32(vy).f32(vz).f32(sizeScale);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        style = r.utf();
        x = r.f64(); y = r.f64(); z = r.f64();
        count = r.u16();
        color = r.i32();
        vx = r.f32(); vy = r.f32(); vz = r.f32();
        sizeScale = r.f32();
    }
}
