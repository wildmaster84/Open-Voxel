package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// S to C: authoritative weather for this player (WEATHER_CLEAR / RAIN /
// SNOW). The server owns the cycle and picks the form from the local biome.
public final class WeatherPacket extends Packet {

    public int weather;

    @Override public int id() { return Protocol.WEATHER; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException { w.u8(weather); }
    @Override public void read(Protocol.PayloadReader r) throws IOException { weather = r.u8(); }
}
