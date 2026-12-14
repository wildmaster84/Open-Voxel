package net.openvoxel.client;

import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.net.packet.Packets;
import net.openvoxel.engine.net.packet.PingPacket;
import net.openvoxel.engine.net.packet.PongPacket;
import net.openvoxel.server.GameServer;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Server-list probe: opens a TCP connection, sends PING as the first frame,
 * reads PONG (online/max), reports RTT + player count. Runs off-thread;
 * the screen polls the result fields on the render thread.
 */
public final class ServerPinger {
    public static final int STATE_PENDING = 0;
    public static final int STATE_OK = 1;
    public static final int STATE_UNREACHABLE = 2;

    /** Live result for one server entry. */
    public static final class Result {
        public volatile int state = STATE_PENDING;
        public volatile long pingMs = -1;
        public volatile int online = -1;
        public volatile int max = -1;
    }

    /** Probes host:port asynchronously. Returns the live Result immediately. */
    public static Result ping(String address) {
        Result r = new Result();
        Thread t = new Thread(() -> probe(address, r), "server-ping");
        t.setDaemon(true);
        t.start();
        return r;
    }

    private static void probe(String address, Result r) {
        String host = address;
        int port = GameServer.DEFAULT_PORT;
        int colon = address.lastIndexOf(':');
        if (colon > 0) {
            host = address.substring(0, colon);
            try { port = Integer.parseInt(address.substring(colon + 1)); }
            catch (NumberFormatException ignored) {}
        }
        try (Socket sock = new Socket()) {
            sock.connect(new InetSocketAddress(host, port), 2000);
            // Bound the PONG read too: a tarpit server that accepts but
            // never answers must not hang the row at "...". A read timeout
            // lands in the catch-all below -> STATE_UNREACHABLE ("Offline").
            sock.setSoTimeout(3000);

            DataOutputStream out = new DataOutputStream(sock.getOutputStream());
            DataInputStream in = new DataInputStream(sock.getInputStream());
            Protocol.writeFrame(out, Packets.encode(new PingPacket()));

            long rttStart = System.nanoTime();
            byte[] frame = Protocol.readFrame(in);
            long rtt = (System.nanoTime() - rttStart) / 1_000_000;
            PongPacket pong = frame == null ? null : (PongPacket) Packets.decode(frame);
            if (pong == null) {
                r.state = STATE_UNREACHABLE;
            } else {
                // The probe reply is the online/max form, not the in-game echo.
                pong.readProbe(new Protocol.PayloadReader(frame, 1));
                r.online = pong.online;
                r.max = pong.max;
                r.pingMs = rtt; // actual PING->PONG round trip, not connect time
                r.state = STATE_OK;
            }
        } catch (Exception e) {
            r.state = STATE_UNREACHABLE;
        }
    }

    private ServerPinger() {}
}
