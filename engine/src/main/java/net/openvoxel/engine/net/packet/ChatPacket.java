package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

// Chat. C to S carries only the message; S to C carries sender + message.
// The two forms are told apart by whether a second string follows.
public final class ChatPacket extends Packet {

    // Empty on the C to S form.
    public String sender = "";
    public String message = "";

    public static ChatPacket toServer(String message) {
        ChatPacket p = new ChatPacket();
        p.message = message;
        return p;
    }

    public static ChatPacket fromServer(String sender, String message) {
        ChatPacket p = new ChatPacket();
        p.sender = sender;
        p.message = message;
        return p;
    }

    @Override public int id() { return Protocol.CHAT; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        if (sender.isEmpty()) {
            w.utf(message);
        } else {
            w.utf(sender).utf(message);
        }
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        String first = r.utf();
        if (r.hasMore()) {
            sender = first;
            message = r.utf();
        } else {
            sender = "";
            message = first;
        }
    }
}
