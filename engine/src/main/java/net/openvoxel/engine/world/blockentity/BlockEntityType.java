package net.openvoxel.engine.world.blockentity;

import net.openvoxel.engine.world.block.BlockType;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Block-entity registry — int ids on disk/wire, string names on top, same
 * scheme as Material. Types are created with a factory; binding a type to a
 * BlockType makes World.setBlock spawn the entity on placement and drop it
 * when the block goes away.
 */
public final class BlockEntityType {
    public interface Factory {
        BlockEntity create(int typeId, int x, int y, int z);
    }

    private static final Map<Integer, BlockEntityType> BY_ID = new HashMap<>();
    private static final Map<String, BlockEntityType> BY_NAME = new HashMap<>();
    private static final Map<Integer, BlockEntityType> BY_BLOCK_ID = new HashMap<>();
    private static int nextAutoId = 1;

    private final int id;
    private final String name;
    private final Factory factory;

    private BlockEntityType(int id, String name, Factory factory) {
        this.id = id;
        this.name = name;
        this.factory = factory;
    }

    public static synchronized BlockEntityType register(String name, int explicitId, Factory factory) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("block entity type needs a name");
        if (BY_NAME.containsKey(name)) throw new IllegalArgumentException("duplicate block entity type: " + name);
        int id = explicitId > 0 ? explicitId : nextAutoId++;
        if (BY_ID.containsKey(id))
            throw new IllegalArgumentException("block entity id " + id + " taken by " + BY_ID.get(id).name);
        BlockEntityType t = new BlockEntityType(id, name, factory);
        BY_ID.put(id, t);
        BY_NAME.put(name, t);
        return t;
    }

    /**
     * A storage container type: a BlockEntity carrying an Inventory of the
     * given size that only accepts stacks passing the filter (acceptedTags /
     * containerTag — see Inventory).
     */
    public static BlockEntityType registerContainer(String name, int explicitId, int size,
                                                    Set<String> acceptedTags, String containerTag) {
        return register(name, explicitId,
                (typeId, x, y, z) -> new ContainerBlockEntity(typeId, x, y, z, size, acceptedTags, containerTag));
    }

    /** Makes placing `block` spawn this entity type (idempotent rebind). */
    public static synchronized void bindBlock(BlockType block, String typeName) {
        BlockEntityType t = BY_NAME.get(typeName);
        if (t == null) throw new IllegalArgumentException("unknown block entity type: " + typeName);
        BY_BLOCK_ID.put(block.getId(), t);
    }

    /** The entity type bound to a block type id, or null. */
    public static BlockEntityType forBlockId(int blockTypeId) { return BY_BLOCK_ID.get(blockTypeId); }

    public static BlockEntityType byId(int id)        { return BY_ID.get(id); }
    public static BlockEntityType byName(String name) { return BY_NAME.get(name); }

    public int id()            { return id; }
    public String typeName()   { return name; }
    public BlockEntity create(int x, int y, int z) { return factory.create(id, x, y, z); }
}
