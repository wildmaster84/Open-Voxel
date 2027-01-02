package net.openvoxel.client.net;

import java.io.IOException;

import net.openvoxel.engine.net.packet.Packet;
import net.openvoxel.engine.net.packet.Packets;

public abstract class ClientPacketHandler {

    private final int id;

    protected ClientPacketHandler(int id) {
        this.id = id;
    }

    public final int id() { return id; }

    public abstract void handle(byte[] frame) throws IOException;

    public abstract static class Typed<P extends Packet> extends ClientPacketHandler {

        private final Class<P> type;

        protected Typed(int id, Class<P> type) {
            super(id);
            this.type = type;
        }

        @Override public final void handle(byte[] frame) throws IOException {
            onPacket(type.cast(Packets.decode(frame)));
        }

        protected abstract void onPacket(P packet) throws IOException;
    }
}
