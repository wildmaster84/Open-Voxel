package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

/** C to S: empty. Login completes only when the server sees this. */
public final class HelloConfirmPacket extends Packet {

    @Override public int id() { return Protocol.HELLO_CONFIRM; }
    @Override public void write(Protocol.PayloadWriter w) throws IOException { }
    @Override public void read(Protocol.PayloadReader r) throws IOException { }
}
