package net.openvoxel.engine.net;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;

/**
 * Open-Voxel wire protocol v10 (current version: VERSION below). TCP, big-endian frames:
 *   [u32 payloadLength][u8 packetId][payload...]
 *
 * C→S  HELLO        0x01  utf gameVersion (exact match required; the version
 *                         string from EngineVersion — the Maven version — IS
 *                         the protocol version), utf username, utf uuid,
 *                         utf token, utf serverId
 * S→C  HELLO_ACK    0x02  u8 ok, utf message, f32 spawnX/Y/Z
 * C→S  HELLO_CONFIRM 0x2B (empty) — client received the ack; the server
 *                         completes the join (and starts sending frames)
 *                         only after this arrives, so no server frame can
 *                         ever land ahead of HELLO_ACK in the outbox
 * S→C  CHUNK        0x03  i32 cx, i32 cz, u32 uncompLen, u32 compLen, zlib bytes
 *                         (ChunkCodec payload: palette + bit-packed states,
 *                          or raw u32 fallback; deflated)
 * C→S  SET_BLOCK    0x04  i32 x, i32 y, i32 z, i32 state   (break = state 0)
 * S→C  BLOCK_UPDATE 0x05  i32 x, i32 y, i32 z, i32 state   (authoritative echo/broadcast)
 * C→S  PLAYER_POS   0x06  f32 x, y, z, u16 yaw, i16 pitch, u8 poseFlags
 *                         [+ f32 yaw, f32 pitch, f32 health appended; EOF-tolerant]
 * S→C  KICK         0x07  utf reason
 */
public final class Protocol {
    // Protocol versioning: there is no independent counter. The game version
    // (EngineVersion — the Maven version) is the protocol version: HELLO
    // carries it and the server requires an exact match. The launcher does
    // version selection, so lockstep strictness is the desired behavior.
    // Format history (kept for reference, newest first):
    //  v15: compact periodic state (f32 pos, u16/i16 centidegree angles).
//  v14: plugin item assets (ASSET 0x24).
    //  v12: server-owned item registry (ITEM_REGISTRY 0x22).
    //  v11: creative palette via server (CREATIVE_SET_HELD 0x21).
    //  v10: server-authoritative item stacks / windows.
    //  v9: server-driven declarative UI. v8: entity riding + sitting.
    //  v7: f64 positions end-to-end. v6: server-authoritative health.
    //  v5: pose flags. v3: collision-free BlockState v2. v2: ChunkCodec.

    // ---- v10: server-authoritative item stacks ----
    // ItemStack payloads are { i32 materialId (0 = empty slot), i32 count,
    // NBT data } — see net/StackIO. Window 0 is the client's own player
    // inventory; window ids 1+ are server-assigned container windows.
    public static final int INVENTORY_SYNC = 0x1B; // S→C: u16 windowId, u8 full, u16 entryCount, [u16 slot, stack]..., u8 hotbarSelection
    public static final int SLOT_CLICK = 0x1C;     // C→S: u16 windowId, u16 slotId, u8 action
    public static final int OPEN_CONTAINER = 0x1D; // C→S: i32 x, i32 y, i32 z — container block pos
    public static final int CONTAINER_OPEN = 0x1E; // S→C: u16 windowId, utf title, u16 size — contents follow via INVENTORY_SYNC
    public static final int CONTAINER_CLOSE = 0x1F;// both ways: u16 windowId

    /** S→C: i32 entityId, main-hand stack, off-hand stack (StackIO encoding).
     *  Broadcast when a player's hands change so remote clients can render
     *  held items; also sent to joining clients for every online player. */
    public static final int ENTITY_HANDS = 0x20;

    /** C→S: i32 blockTypeId — creative palette selection: grant this block
     *  to my main hand. The server builds the stack; the INV sync confirms. */
    public static final int CREATIVE_SET_HELD = 0x21;

    /** S→C: custom (non-block) material definitions, sent once at join
     *  before the first INVENTORY_SYNC:
     *  u8 count, then per material: i32 id, utf name, utf model ("" = none),
     *  utf texture ("" = none), i32 maxStack, u8 behavior ordinal,
     *  utf behaviorTarget ("" = none), u8 flags (bit0 animated),
     *  u8 tagCount, tagCount x utf tag. */
    public static final int ITEM_REGISTRY = 0x22;

    /** C→S: i32 GLFW key code — an in-world key press edge (no GUI open).
     *  Informational; the server posts PlayerKeyPressEvent to plugins. */
    // 0x23 retired (was KEY_PRESS, v13 plugin keybind relay — removed:
    // key binds belong to the game, not 3rd-party plugins).

    /** S→C: utf path, i32 byteLen, byteLen raw bytes — a server-pushed
     *  asset file (plugin item texture/model). Written to the client's
     *  asset cache; textures/models resolve cache-first. */
    public static final int ASSET = 0x24;
public static final int SET_RENDER_DISTANCE = 0x25; // C→S: u8 renderDistance — server streams/prunes per client
public static final int PARTICLE = 0x26;           // S→C: utf style, f64 x,y,z, u16 count, i32 color,
public static final int GAME_MODE = 0x27;          // S→C: u8 mode — authoritative per-player
                                                   // game mode (MODE_SURVIVAL / MODE_CREATIVE).
                                                   // The client gates the creative palette (E)
                                                   // on it; the server MUST reject
                                                   // CREATIVE_SET_HELD from non-creative
                                                   // players regardless of what the client does.
public static final int MODE_SURVIVAL = 0;
public static final int MODE_CREATIVE = 1;
public static final int WEATHER = 0x28;           // S→C: u8 weather — authoritative
                                                   // world weather for this player
                                                   // (WEATHER_CLEAR / RAIN / SNOW).
                                                   // The server owns the cycle and
                                                   // picks the form from the local
                                                   // biome; the client only renders
                                                   // the ambient particle column.
public static final int WEATHER_CLEAR = 0;
public static final int WEATHER_RAIN = 1;
public static final int WEATHER_SNOW = 2;
public static final int TIME = 0x29;               // S→C: u32 worldTicks — authoritative
                                                   // world clock, 20 tps. DAY_TICKS per
                                                   // in-game day (20 min). Clients advance
                                                   // locally between pushes and resync on
                                                   // each packet, so every player sees the
                                                   // same sun/moon phase.
public static final int CLOUDS = 0x2A;             // S→C: u8 cover 0..255 — sky cloud
                                                   // cover for weather visuals. The server
                                                   // ramps cover up BEFORE a scheduled storm
                                                   // (heavy clouds telegraph rain) and eases
                                                   // it back after; the client renders the
                                                   // cloud layer + overcast sky from it.
public static final int DAY_TICKS = 24000;         // one in-game day: 24000 ticks @ 20 tps
                                                   // = 20 minutes. t=0 sunrise, t/24000=0.25
                                                   // noon, 0.5 sunset, 0.75 midnight.
                                                   // f32 vx,vy,vz, f32 sizeScale — plugin-driven effect

    // SLOT_CLICK actions (MC-style cursor stack)
    public static final int CLICK_LEFT = 0;      // pickup all / place all / swap with cursor
    public static final int CLICK_RIGHT = 1;     // pickup half / place one
    public static final int CLICK_SHIFT = 2;     // move stack to the other inventory
    public static final int CLICK_DROP = 4;      // drop whole stack from slot
    public static final int CLICK_DROP_ONE = 5;  // drop a single item from slot
    public static final int CLICK_HOTBAR = 6;    // hotbar wheel select: pointer only, no item movement

    // v15: login completes only when the client confirms the ack — the
    // server sends nothing else to the connection until this arrives, so
    // no server frame can land ahead of HELLO_ACK in the outbox.
    public static final int HELLO_CONFIRM = 0x2B;

    // Reserved slot ids within window 0 (the player's own hands)
    public static final int SLOT_MAIN_HAND = 0xFFFE;
    public static final int SLOT_OFF_HAND = 0xFFFF;
    /** The stack held on the cursor during window interactions (synced in
     *  every INVENTORY_SYNC for the window being interacted with). */
    public static final int SLOT_CURSOR = 0xFFFD;
    /** C→S SLOT_CLICK special: the click landed OUTSIDE the window with a
     *  stack on the cursor — throw it into the world (MC convention:
     *  CLICK_DROP = whole stack, CLICK_DROP_ONE = a single item). */
    public static final int SLOT_OUTSIDE = 0xFFFC;

    public static final int MAX_INVENTORY_SLOTS = 512; // sanity cap for incoming syncs

    // Pose flag bits (PLAYER_POS / PLAYER_STATE trailing u8).
    public static final int POSE_CROUCH   = 1;
    public static final int POSE_SPRINT   = 2;
    public static final int POSE_AIRBORNE = 4;
    public static final int POSE_SITTING  = 8;
    public static final int POSE_RIDING   = 16;

    public static final int HELLO = 0x01;
    public static final int HELLO_ACK = 0x02;
    public static final int CHUNK = 0x03;
    public static final int SET_BLOCK = 0x04;
    public static final int BLOCK_UPDATE = 0x05;
    public static final int PLAYER_POS = 0x06;
    // v2: yaw + pitch appended so other players render facing where you look.
    public static final int KICK = 0x07;
    public static final int PING = 0x08;
    public static final int PONG = 0x09;
    public static final int PLAYER_JOIN = 0x0A; // utf uuid, utf username
    public static final int PLAYER_LEAVE = 0x0B; // utf uuid
    public static final int PLAYER_STATE = 0x0C; // i32 entityId, f32 x,y,z, u16 yaw, i16 pitch, u8 flags
    public static final int CHAT = 0x0D;         // C→S: utf message | S→C: utf sender, utf message
    public static final int ENTITY_SPAWN = 0x0E;  // S→C: i32 id, u8 type, f64 x,y,z, f64 vx,vy,vz, [type-specific]
    public static final int ENTITY_REMOVE = 0x0F; // S→C: i32 id
    public static final int PLAYER_SWING = 0x10;  // C→S: (empty) | S→C: i32 entityId — interact arm swing
    public static final int HEALTH = 0x11;        // S→C: f32 health, u8 dead — authoritative
    public static final int RESPAWN = 0x12;       // C→S: (empty) — death-screen respawn request
    public static final int SPAWN = 0x13;         // S→C: f64 x,y,z, u8 flags — force client position
    public static final int ENTITY_VELOCITY = 0x14; // S→C: i32 id, f64 vx,vy,vz — mid-flight update
    public static final int ENTITY_RIDE = 0x15;     // S→C: i32 vehicleId (0 = dismounted) — tells the
                                                    //     receiving client its own player (dis)mounted
                                                    // C→S: (empty) — dismount request (sneak while riding)

    public static final int UI_OPEN = 0x16;       // S->C: i32 uiId, utf title, u8 wPct, u8 hPct, u8 count,
                                                  //       [u8 type, utf id, utf text, utf value, utf extra,
                                                  //        u8 x, u8 y, u8 w, u8 h, utf windowId] x count
                                                  //       type: 1=label 2=button 3=textField 4=toggle
                                                  //             5=choice 6=progress 7=spacer 8=separator
                                                  //             9=image 10=rect 11=window
                                                  //       window: id=windowId, text=title, at()=initial rect;
                                                  //             elements with that windowId lay out in its
                                                  //             content area (% of window) and move with it
                                                  //             (client-side drag/z-order/close chrome)
                                                  //       toggle: value "true"/"false", text=label
                                                  //       choice: extra=options joined \n, value=selected
                                                  //       progress: value=fraction 0..1, text=label
                                                  //       image: extra=assetId, clickable when id set
                                                  //       rect: value=#RRGGBB or #RRGGBBAA
                                                  //       wPct/hPct: window size as % of screen (0=default)
                                                  //       x/y/w/h: position as % of content area
                                                  //       (all four 0 = automatic vertical flow)
    public static final int UI_CLOSE = 0x17;      // S->C: i32 uiId
    public static final int UI_EVENT = 0x18;      // C->S: i32 uiId, utf elementId, utf action
                                                  //       ("click"|"text"|"toggle"|"change"|"close"), utf value
    public static final int UI_UPDATE = 0x19;     // S->C: i32 uiId, utf elementId, u8 flags
                                                  //       (bit0 text follows, bit1 value follows), [utf text], [utf value]
    public static final int UI_ASSET = 0x1A;      // S->C: utf assetId, u32 pngLen, png bytes.
                                                  //       Sent before UI_OPEN; decoded client-side,
                                                  //       cached for the connection's lifetime.
    // UI wire caps (client enforces on parse, server enforces on build):
    public static final int UI_MAX_ELEMENTS = 96;
    public static final int UI_MAX_TEXT = 256;
    public static final int UI_MAX_TITLE = 64;
    public static final int UI_MAX_ID = 32;
    public static final int UI_MAX_OPTIONS = 12;
    public static final int UI_MAX_ASSETS = 32;
    public static final int UI_MAX_ASSET_BYTES = 65536;
    public static final int UI_MAX_ASSET_DIM = 256; // max PNG width/height in px

    public static final int MAX_FRAME = 8 * 1024 * 1024; // 8MB sanity cap

    // ---- wire quantization (v15) ----
    // Periodic state is the idle traffic bottleneck, so positions ride as
    // f32 (voxel worlds are far inside f32's exact-integer range) and
    // angles as integer centidegrees. Shared by both ends so encode and
    // decode can never drift apart.

    /** Yaw to u16 centidegrees, normalized to [0, 360). */
    public static int yawToWire(double deg) {
        double n = deg % 360.0;
        if (n < 0) n += 360.0;
        return (int) Math.round(n * 100.0) & 0xFFFF;
    }

    public static double yawFromWire(int v) { return (v & 0xFFFF) / 100.0; }

    /** Pitch to i16 centidegrees, clamped to +/-90 degrees. */
    public static int pitchToWire(double deg) {
        return (int) Math.round(Math.max(-90.0, Math.min(90.0, deg)) * 100.0);
    }

    public static double pitchFromWire(int v) { return v / 100.0; }

    private Protocol() {}

    /** Writes one frame. payload[0] must be the packet id.
     *  Locks on the target stream: frames on the SAME connection can't
     *  interleave, but one slow connection never stalls the others
     *  (the old static lock was one global stall point). */
    public static void writeFrame(DataOutputStream out, byte[] payload) throws IOException {
        synchronized (out) {
            out.writeInt(payload.length);
            out.write(payload);
            out.flush();
        }
    }

    /** Reads one frame (blocking). Returns payload including the id byte. */
    public static byte[] readFrame(DataInputStream in) throws IOException {
        int len;
        try {
            len = in.readInt();
        } catch (EOFException e) {
            return null;
        }
        if (len <= 0 || len > MAX_FRAME) throw new IOException("bad frame length " + len);
        byte[] payload = new byte[len];
        in.readFully(payload);
        return payload;
    }

    /** Helper: growable little buffer for building payloads (big-endian). */
    public static final class PayloadWriter {
        private final java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        private final DataOutputStream out = new DataOutputStream(buf);

        public PayloadWriter id(int packetId) { u8(packetId); return this; }
        public PayloadWriter u8(int v) { try { out.writeByte(v); } catch (IOException e) { throw new RuntimeException(e); } return this; }
    public PayloadWriter u16(int v) { try { out.writeShort(v & 0xffff); } catch (IOException e) { throw new RuntimeException(e); } return this; }
    public PayloadWriter i16(int v) { try { out.writeShort(v); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter i32(int v) { try { out.writeInt(v); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter u32(long v) { return i32((int) (v & 0xffffffffL)); }
        public PayloadWriter i64(long v) { try { out.writeLong(v); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter f32(float v) { try { out.writeFloat(v); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter f64(double v) { try { out.writeDouble(v); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter utf(String s) { try { out.writeUTF(s == null ? "" : s); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter bytes(byte[] b) { try { out.write(b); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public byte[] toArray() { return buf.toByteArray(); }

        /** Raw view for payloads that need DataOutput (StackIO, NBT, ...).
         *  Without this, callers bounce through a scratch ByteArrayOutputStream
         *  just to reach writeUTF/writeShort. */
        public DataOutputStream out() { return out; }
    }

    /** Reader over a received payload (position 0 = packet id, already consumed by caller). */
    public static final class PayloadReader {
        private final DataInputStream in;
        public PayloadReader(byte[] payload, int offset) {
            in = new DataInputStream(new java.io.ByteArrayInputStream(payload, offset, payload.length - offset));
        }
        public int u8() throws IOException { return in.readByte() & 0xff; }
    public int u16() throws IOException { return in.readShort() & 0xffff; }
    public int i16() throws IOException { return in.readShort(); }
        public int i32() throws IOException { return in.readInt(); }
        public long u32() throws IOException { return in.readInt() & 0xffffffffL; }
        public long i64() throws IOException { return in.readLong(); }
        public float f32() throws IOException { return in.readFloat(); }
        public double f64() throws IOException { return in.readDouble(); }
        public String utf() throws IOException { return in.readUTF(); }
        public void bytes(byte[] dst) throws IOException { in.readFully(dst); }

        /** Raw view for payloads that need DataInput (StackIO, NBT, ...). */
        public DataInputStream in() { return in; }

        /** True when unread bytes remain. For trailing fields that older
         *  senders omitted (EOF-tolerant reads). */
        public boolean hasMore() {
            try { return in.available() > 0; } catch (IOException e) { return false; }
        }
    }
}
