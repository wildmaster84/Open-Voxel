package net.openvoxel.client.debug;

import net.openvoxel.client.net.NetClient;
import net.openvoxel.client.net.RemoteWorld;
import net.openvoxel.client.SessionInfo;
import net.openvoxel.server.GameServer;

/**
 * Teleport debug tool: connect to a server, report the welcome/spawn,
 * then watch PLAYER_STATE/SPAWN traffic while a teleport is triggered
 * externally (plugin or /tp). Dev-only; run from the client module.
 */
public final class TpDebug {
    public static void main(String[] args) throws Exception {
        RemoteWorld world = new RemoteWorld();
        final String[] selfUuid = {null};
        NetClient client = new NetClient(world, new NetClient.Listener() {
            @Override public void onWelcome(double x, double y, double z, float health) {
                System.out.println("[t] welcome at " + x + "," + y + "," + z + " hp=" + health);
            }
            @Override public void onKicked(String reason) { System.out.println("[t] KICKED: " + reason); }
            @Override public void onDisconnected() { System.out.println("[t] disconnected"); }
            @Override public void onHealth(float health, boolean dead) {
                System.out.println("[t] HEALTH " + health + (dead ? " dead" : ""));
            }
            @Override public void onServerSpawn(double x, double y, double z, boolean isRespawn) {
                System.out.println("[t] SPAWN " + x + "," + y + "," + z
                        + (isRespawn ? " (respawn)" : " (teleport)"));
            }
        });

        client.connect("127.0.0.1", GameServer.DEFAULT_PORT, SessionInfo.fromArgs(args),
                "127.0.0.1:" + GameServer.DEFAULT_PORT);
        System.out.println("[t] connected; uuid seen in joins will identify self");

        // Report join/part traffic for 60s, then exit.
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline && client.isRunning()) {
            Thread.sleep(500);
        }
        client.disconnect();
    }
}
