package net.openvoxel.engine.net.packet;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import net.openvoxel.engine.net.Protocol;
import net.openvoxel.engine.world.block.BlockRegistry;

// S to C: server-owned plugin block registry (v16). Arrives at join after
// the ASSET push (its models must already be in the client's asset cache)
// and before any chunk packet. The push REPLACES the previous session's
// set, so switching servers cannot leave a stale custom block behind.
public final class BlockRegistryPacket extends Packet {

    public final List<BlockRegistry.SyncedDef> defs = new ArrayList<>();

    @Override public int id() { return Protocol.BLOCK_REGISTRY; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.u8(defs.size());
        for (BlockRegistry.SyncedDef d : defs) {
            w.i32(d.id).utf(d.name);
            w.u8(d.models.size());
            for (String m : d.models) w.utf(m == null ? "" : m);
            int flags = (d.solid ? 1 : 0)
                    | (d.foliage ? 2 : 0)
                    | (d.burnable ? 4 : 0)
                    | (d.occludesLight ? 8 : 0);
            w.u8(flags)
             .u8(d.lightEmission & 0xFF)
             .u8(d.renderLayer & 0xFF)
             .utf(d.soundGroup == null ? "" : d.soundGroup)
             .i32(d.tickDelay)
             .u8(d.placeableOn.size());
            for (String p : d.placeableOn) w.utf(p);
        }
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        defs.clear();
        int count = r.u8();
        for (int i = 0; i < count; i++) {
            int id = r.i32();
            String name = r.utf();
            int modelCount = r.u8();
            List<String> models = new ArrayList<>(modelCount);
            for (int m = 0; m < modelCount; m++) models.add(r.utf());
            int flags = r.u8();
            int lightEmission = r.u8();
            int renderLayer = r.u8();
            String soundGroup = r.utf();
            int tickDelay = r.i32();
            int onCount = r.u8();
            List<String> placeableOn = new ArrayList<>(onCount);
            for (int p = 0; p < onCount; p++) placeableOn.add(r.utf());
            defs.add(new BlockRegistry.SyncedDef(id, name, models,
                    (flags & 1) != 0, (flags & 2) != 0,
                    (flags & 4) != 0, (flags & 8) != 0,
                    lightEmission, renderLayer,
                    soundGroup.isEmpty() ? "stone" : soundGroup,
                    tickDelay, placeableOn));
        }
    }
}
