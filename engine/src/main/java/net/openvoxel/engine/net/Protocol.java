package net.openvoxel.engine.net;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;

/**
 * Open-Voxel wire protocol v10 (current version: VERSION below). TCP, big-endian frames:
 *   [u32 payloadLength][u8 packetId][payload...]
 *
 * C→S  HELLO        0x01  u32 protocol, utf username, utf uuid, utf token, utf serverId
 * S→C  HELLO_ACK    0x02  u8 ok, utf message, f32 spawnX/Y/Z
 * S→C  CHUNK        0x03  i32 cx, i32 cz, u32 uncompLen, u32 compLen, zlib bytes
 *                         (ChunkCodec payload: palette + bit-packed states,
 *                          or raw u32 fallback; deflated)
 * C→S  SET_BLOCK    0x04  i32 x, i32 y, i32 z, i32 state   (break = state 0)
 * S→C  BLOCK_UPDATE 0x05  i32 x, i32 y, i32 z, i32 state   (authoritative echo/broadcast)
 * C→S  PLAYER_POS   0x06  f32 x, f32 y, f32 z              (drives chunk streaming)
 *                         [+ f32 yaw, f32 pitch, f32 health appended; EOF-tolerant]
 * S→C  KICK         0x07  utf reason
 */
public final class Protocol {
    /** Current wire version. History, newest first:
     *  v9: server-driven declarative UI. The server sends a bounded element
     *      list (labels/buttons/inputs/toggles/choices/progress bars); the
     *      client renders it with its own widgets and reports interactions
     *      back. No executable layout, ever.
     *  v8: entity riding + sitting. ENTITY_RIDE (0x15) mounts/dismounts/sits;
     *      POSE_SITTING = seated with no vehicle, POSE_RIDING = passenger -
     *      both join the pose flag bits. ENTITY_RIDE S→C i32: vehicle entity
     *      id (>0), 0 = stand, -1 = sit (no vehicle). C→S empty: stand up
     *      (dismount or unsit).
     *  v7: positions are f64 end-to-end (true infinite world — f32 quantized
     *      past ~16.7M blocks). ENTITY_SPAWN carries initial velocity;
     *      ENTITY_VELOCITY (0x14) updates it mid-flight (thrown entities).
     *  v6: health is server-authoritative — HEALTH pushes health/death,
     *      RESPAWN requests a respawn, SPAWN force-positions the client.
     *      PLAYER_POS's health field is legacy (server ignores it).
     *  v5: PLAYER_POS/PLAYER_STATE carry a trailing u8 pose-flags byte
     *      (bit0 crouch, bit1 sprint, bit2 airborne); PLAYER_SWING added.
     *  v3: block-state property bits are collision-free (BlockState v2 layout).
     *  v2: CHUNK payload is palette + bit-packed (ChunkCodec) instead of raw u32s. */
public static final int VERSION = 10;

    // ---- v10: server-authoritative item stacks ----
    // ItemStack payloads are { i32 materialId (0 = empty slot), i32 count,
    // NBT data } — see net/StackIO. Window 0 is the client's own player
    // inventory; window ids 1+ are server-assigned container windows.
    public static final int INVENTORY_SYNC = 0x1B; // S→C: u16 windowId, u8 full, u16 entryCount, [u16 slot, stack]...
    public static final int SLOT_CLICK = 0x1C;     // C→S: u16 windowId, u16 slotId, u8 action
    public static final int OPEN_CONTAINER = 0x1D; // C→S: i32 x, i32 y, i32 z — container block pos
    public static final int CONTAINER_OPEN = 0x1E; // S→C: u16 windowId, utf title, u16 size — contents follow via INVENTORY_SYNC
    public static final int CONTAINER_CLOSE = 0x1F;// both ways: u16 windowId

    /** S→C: i32 entityId, main-hand stack, off-hand stack (StackIO encoding).
     *  Broadcast when a player's hands change so remote clients can render
     *  held items; also sent to joining clients for every online player. */
    public static final int ENTITY_HANDS = 0x20;

    // SLOT_CLICK actions (MC-style cursor stack)
    public static final int CLICK_LEFT = 0;      // pickup all / place all / swap with cursor
    public static final int CLICK_RIGHT = 1;     // pickup half / place one
    public static final int CLICK_SHIFT = 2;     // move stack to the other inventory
    public static final int CLICK_DROP = 4;      // drop whole stack from slot
    public static final int CLICK_DROP_ONE = 5;  // drop a single item from slot

    // Reserved slot ids within window 0 (the player's own hands)
    public static final int SLOT_MAIN_HAND = 0xFFFE;
    public static final int SLOT_OFF_HAND = 0xFFFF;
    /** The stack held on the cursor during window interactions (synced in
     *  every INVENTORY_SYNC for the window being interacted with). */
    public static final int SLOT_CURSOR = 0xFFFD;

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
    public static final int PLAYER_STATE = 0x0C; // utf uuid, f64 x,y,z, f32 yaw, pitch, u8 flags
    public static final int CHAT = 0x0D;         // C→S: utf message | S→C: utf sender, utf message
    public static final int ENTITY_SPAWN = 0x0E;  // S→C: i32 id, u8 type, f64 x,y,z, f64 vx,vy,vz, [type-specific]
    public static final int ENTITY_REMOVE = 0x0F; // S→C: i32 id
    public static final int PLAYER_SWING = 0x10;  // C→S: (empty) | S→C: utf uuid — interact arm swing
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
    public static final int UI_MAX_ELEMENTS = 24;
    public static final int UI_MAX_TEXT = 256;
    public static final int UI_MAX_TITLE = 64;
    public static final int UI_MAX_ID = 32;
    public static final int UI_MAX_OPTIONS = 12;
    public static final int UI_MAX_ASSETS = 32;
    public static final int UI_MAX_ASSET_BYTES = 65536;
    public static final int UI_MAX_ASSET_DIM = 256; // max PNG width/height in px

    public static final int MAX_FRAME = 8 * 1024 * 1024; // 8MB sanity cap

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
        public PayloadWriter i32(int v) { try { out.writeInt(v); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter u32(long v) { return i32((int) (v & 0xffffffffL)); }
        public PayloadWriter i64(long v) { try { out.writeLong(v); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter f32(float v) { try { out.writeFloat(v); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter f64(double v) { try { out.writeDouble(v); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter utf(String s) { try { out.writeUTF(s == null ? "" : s); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter bytes(byte[] b) { try { out.write(b); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public byte[] toArray() { return buf.toByteArray(); }
    }

    /** Reader over a received payload (position 0 = packet id, already consumed by caller). */
    public static final class PayloadReader {
        private final DataInputStream in;
        public PayloadReader(byte[] payload, int offset) {
            in = new DataInputStream(new java.io.ByteArrayInputStream(payload, offset, payload.length - offset));
        }
        public int u8() throws IOException { return in.readByte() & 0xff; }
        public int i32() throws IOException { return in.readInt(); }
        public long u32() throws IOException { return in.readInt() & 0xffffffffL; }
        public long i64() throws IOException { return in.readLong(); }
        public float f32() throws IOException { return in.readFloat(); }
        public double f64() throws IOException { return in.readDouble(); }
        public String utf() throws IOException { return in.readUTF(); }
        public void bytes(byte[] dst) throws IOException { in.readFully(dst); }
    }
}
