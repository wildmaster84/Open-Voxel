package net.openvoxel.engine.net.packet;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

import net.openvoxel.engine.entity.EntityType;
import net.openvoxel.engine.net.Protocol;

// Type-specific tail of an ENTITY_SPAWN. This is the sub-registry that
// replaces the "if (entityType == 1) ... else if (entityType == 2)" chain:
// adding an entity kind is one class plus one line here, and the compiler
// enforces that both halves of the codec exist.
//
// Wire compatibility: the tail bytes must not change. Unknown types decode
// to null and the caller drops the spawn, exactly as the old chain did.
public abstract class SpawnPayload {

    private static final Map<Integer, Supplier<SpawnPayload>> BY_TYPE = new HashMap<>();

    static {
        BY_TYPE.put(EntityType.FALLING_BLOCK.id, FallingBlockSpawn::new);
        BY_TYPE.put(EntityType.ITEM.id, ItemSpawn::new);
        BY_TYPE.put(EntityType.DEBUG.id, DebugSpawn::new);
    }

    // Null for an unknown entity type (forward-compat: drop the spawn).
    public static SpawnPayload forType(int typeId) {
        Supplier<SpawnPayload> f = BY_TYPE.get(typeId);
        return f == null ? null : f.get();
    }

    public abstract int typeId();

    public abstract void write(Protocol.PayloadWriter w) throws IOException;

    public abstract void read(Protocol.PayloadReader r) throws IOException;
}
