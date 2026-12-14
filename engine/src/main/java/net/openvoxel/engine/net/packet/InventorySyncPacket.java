package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.net.StackIO;

// S to C: server-authoritative inventory push (v10). Window 0 is the
// player's own inventory; 1+ are server-assigned containers. A null stack
// means an empty slot.
public final class InventorySyncPacket extends Packet {

    public int windowId;
    public boolean full;
    public int[] slots = new int[0];
    public ItemStack[] stacks = new ItemStack[0];
    public int hotbarSelection;

    @Override public int id() { return Protocol.INVENTORY_SYNC; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.u16(windowId).u8(full ? 1 : 0).u16(slots.length);
        for (int i = 0; i < slots.length; i++) {
            w.u16(slots[i]);
            StackIO.write(w.out(), stacks[i]);
        }
        w.u8(hotbarSelection);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        windowId = r.u16();
        full = r.u8() != 0;
        // Over-cap counts are truncated, never trusted.
        int count = Math.min(r.u16(), Protocol.MAX_INVENTORY_SLOTS + 8);
        slots = new int[count];
        stacks = new ItemStack[count];
        for (int i = 0; i < count; i++) {
            slots[i] = r.u16();
            stacks[i] = StackIO.read(r.in());
        }
        hotbarSelection = r.u8();
    }
}
