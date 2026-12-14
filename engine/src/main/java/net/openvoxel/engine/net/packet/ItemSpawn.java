package net.openvoxel.engine.net.packet;

import java.io.IOException;

import net.openvoxel.engine.entity.EntityType;
import net.openvoxel.engine.item.ItemStack;
import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.net.StackIO;

// ENTITY_SPAWN tail for ITEM: the ground-drop stack. StackIO needs a
// DataOutput, which is why PayloadWriter now exposes out() - the old code
// bounced this through a scratch ByteArrayOutputStream.
public final class ItemSpawn extends SpawnPayload {

    public ItemStack stack;

    @Override public int typeId() { return EntityType.ITEM.id; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        StackIO.write(w.out(), stack);
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        stack = StackIO.read(r.in());
    }
}
