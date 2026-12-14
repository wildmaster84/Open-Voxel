package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

/** C to S: login request. The version string is the protocol version. */
public final class HelloPacket extends Packet {

    public String version = "";
    public String username = "";
    public String uuid = "";
    public String token = "";
    public String serverId = "";

    @Override public int id() { return Protocol.HELLO; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.utf(version).utf(username).utf(uuid).utf(token).utf(serverId);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        version = r.utf();
        username = r.utf();
        uuid = r.utf();
        token = r.utf();
        serverId = r.utf();
    }
}
