package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.net.StackIO;

// S to C: a remote player's held items. Our own hands arrive via window-0
// inventory sync instead, so a frame resolving to the local player is
// ignored by the handler.
public final class EntityHandsPacket extends Packet {

    public int entityId;
    public ItemStack mainHand;
    public ItemStack offHand;

    @Override public int id() { return Protocol.ENTITY_HANDS; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.i32(entityId);
        StackIO.write(w.out(), mainHand);
        StackIO.write(w.out(), offHand);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        entityId = r.i32();
        mainHand = StackIO.read(r.in());
        offHand = StackIO.read(r.in());
    }
}
