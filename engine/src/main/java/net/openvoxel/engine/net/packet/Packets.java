package net.openvoxel.engine.net.packet;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

import net.openvoxel.engine.net.Protocol;

/**
 * Id to factory registry, so packet dispatch is a map lookup instead of a
 * switch. Registration is an explicit static list: greppable, loud when a
 * packet is forgotten, and free at runtime.
 *
 * <p>Unknown ids decode to {@code null} rather than throwing, matching the
 * old switch's fall-through - a newer server must be able to send a packet
 * an older client does not know without killing the connection.
 */
public final class Packets {

    private static final Map<Integer, Supplier<Packet>> BY_ID = new HashMap<>();

    private Packets() {}

    public static void register(int id, Supplier<Packet> factory) {
        Supplier<Packet> prev = BY_ID.put(id, factory);
        if (prev != null) {
            throw new IllegalStateException("duplicate packet id 0x"
                    + Integer.toHexString(id));
        }
    }

    /** True when this id has a registered class. */
    public static boolean knows(int id) {
        return BY_ID.containsKey(id);
    }

    /** Decodes a full frame (id byte at index 0). Null for unknown ids. */
    public static Packet decode(byte[] frame) throws IOException {
        Supplier<Packet> f = BY_ID.get(frame[0] & 0xff);
        if (f == null) return null;
        Packet p = f.get();
        p.read(new Protocol.PayloadReader(frame, 1));
        return p;
    }

    /** Encodes a packet into a full frame (id byte first). */
    public static byte[] encode(Packet p) throws IOException {
        Protocol.PayloadWriter w = new Protocol.PayloadWriter().id(p.id());
        p.write(w);
        return w.toArray();
    }

    static {
        // ---- handshake ----
        register(Protocol.HELLO,          HelloPacket::new);
        register(Protocol.HELLO_ACK,      HelloAckPacket::new);
        register(Protocol.HELLO_CONFIRM,  HelloConfirmPacket::new);
        register(Protocol.KICK,           KickPacket::new);
        register(Protocol.PING,           PingPacket::new);
        register(Protocol.PONG,           PongPacket::new);

        // ---- world ----
        register(Protocol.CHUNK,          ChunkPacket::new);
        register(Protocol.SET_BLOCK,      SetBlockPacket::new);
        register(Protocol.BLOCK_UPDATE,   BlockUpdatePacket::new);

        // ---- players ----
        register(Protocol.PLAYER_POS,     PlayerPosPacket::new);
        register(Protocol.PLAYER_JOIN,    PlayerJoinPacket::new);
        register(Protocol.PLAYER_LEAVE,   PlayerLeavePacket::new);
        register(Protocol.PLAYER_STATE,   PlayerStatePacket::new);
        register(Protocol.PLAYER_SWING,   PlayerSwingPacket::new);
        register(Protocol.CHAT,           ChatPacket::new);
        register(Protocol.HEALTH,         HealthPacket::new);
        register(Protocol.RESPAWN,        RespawnPacket::new);
        register(Protocol.SPAWN,          SpawnPacket::new);
        register(Protocol.GAME_MODE,      GameModePacket::new);

        // ---- entities ----
        register(Protocol.ENTITY_SPAWN,    EntitySpawnPacket::new);
        register(Protocol.ENTITY_REMOVE,   EntityRemovePacket::new);
        register(Protocol.ENTITY_VELOCITY, EntityVelocityPacket::new);
        register(Protocol.ENTITY_RIDE,     EntityRidePacket::new);
        register(Protocol.ENTITY_HANDS,    EntityHandsPacket::new);

        // ---- inventory ----
        register(Protocol.INVENTORY_SYNC,  InventorySyncPacket::new);
        register(Protocol.SLOT_CLICK,      SlotClickPacket::new);
        register(Protocol.OPEN_CONTAINER,  OpenContainerPacket::new);
        register(Protocol.CONTAINER_OPEN,  ContainerOpenPacket::new);
        register(Protocol.CONTAINER_CLOSE, ContainerClosePacket::new);
        register(Protocol.CREATIVE_SET_HELD, CreativeSetHeldPacket::new);
        register(Protocol.ITEM_REGISTRY,   ItemRegistryPacket::new);
        register(Protocol.BLOCK_REGISTRY,  BlockRegistryPacket::new);

        // ---- crafting ----
        register(Protocol.RECIPE_SYNC,   RecipeSyncPacket::new);
        register(Protocol.CRAFT_REQUEST, CraftRequestPacket::new);
        register(Protocol.CRAFT_RESULT,  CraftResultPacket::new);
        register(Protocol.PICK_BLOCK,    PickBlockPacket::new);

        // ---- server-driven UI ----
        register(Protocol.UI_OPEN,   UiOpenPacket::new);
        register(Protocol.UI_CLOSE,  UiClosePacket::new);
        register(Protocol.UI_EVENT,  UiEventPacket::new);
        register(Protocol.UI_UPDATE, UiUpdatePacket::new);
        register(Protocol.UI_ASSET,  UiAssetPacket::new);

        // ---- misc ----
        register(Protocol.ASSET,               AssetPacket::new);
        register(Protocol.PARTICLE,            ParticlePacket::new);
        register(Protocol.SET_RENDER_DISTANCE, SetRenderDistancePacket::new);
        register(Protocol.WEATHER,             WeatherPacket::new);
        register(Protocol.TIME,                TimePacket::new);
        register(Protocol.CLOUDS,              CloudsPacket::new);
    }
}
