package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.net.Protocol;

/**
 * Base for one class per wire packet. A packet owns its own encode and
 * decode, so the payload layout lives next to the fields it describes
 * instead of in a switch arm somewhere else.
 *
 * <p>Wire compatibility is absolute: the protocol version IS the game
 * version and the server requires an exact match, so {@link #write} must
 * emit the same bytes the old hand-rolled writer did, in the same order.
 * Refactoring a packet onto this base must not change a single byte.
 *
 * <p>Direction is NOT part of the class: CHAT, CONTAINER_CLOSE and
 * ENTITY_RIDE are both-way. Direction belongs to the handler registration,
 * not here.
 */
public abstract class Packet {

    /** Wire id (Protocol.XXX). Written as the frame's first byte. */
    public abstract int id();

    /** Encodes the payload AFTER the id byte. */
    public abstract void write(Protocol.PayloadWriter w) throws IOException;

    /** Decodes the payload AFTER the id byte. */
    public abstract void read(Protocol.PayloadReader r) throws IOException;
}
