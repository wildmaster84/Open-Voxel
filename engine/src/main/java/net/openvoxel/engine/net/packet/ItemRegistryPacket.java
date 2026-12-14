package net.openvoxel.engine.net.packet;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import net.openvoxel.engine.item.Material;
import net.openvoxel.engine.net.Protocol;

// S to C: server-owned item registry (v12). Arrives at join, before any
// stack-bearing packet. The push REPLACES the previous session's set, so
// switching servers cannot collide with stale local ids.
public final class ItemRegistryPacket extends Packet {

    public final List<Material.SyncedDef> defs = new ArrayList<>();

    @Override public int id() { return Protocol.ITEM_REGISTRY; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.u8(defs.size());
        for (Material.SyncedDef d : defs) {
            w.i32(d.id).utf(d.name)
             .utf(d.modelPath == null ? "" : d.modelPath)
             .utf(d.texturePath == null ? "" : d.texturePath)
             .i32(d.maxStack)
             .u8(d.behavior.ordinal())
             .utf(d.behaviorTarget == null ? "" : d.behaviorTarget)
             .u8(d.animated ? 1 : 0)
             .u8(d.tags.size());
            for (String tag : d.tags) w.utf(tag);
        }
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        defs.clear();
        int count = r.u8();
        for (int i = 0; i < count; i++) {
            int id = r.i32();
            String name = r.utf();
            String model = r.utf();
            String texture = r.utf();
            int maxStack = r.i32();
            Material.Behavior behavior = Material.Behavior.values()[r.u8()];
            String target = r.utf();
            boolean animated = r.u8() != 0;
            int tagCount = r.u8();
            Set<String> tags = new LinkedHashSet<>();
            for (int t = 0; t < tagCount; t++) tags.add(r.utf());
            defs.add(new Material.SyncedDef(name, id,
                    model.isEmpty() ? null : model,
                    texture.isEmpty() ? null : texture,
                    maxStack, tags, behavior,
                    target.isEmpty() ? null : target, animated));
        }
    }
}
