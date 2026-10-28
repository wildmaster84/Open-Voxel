package net.openvoxel.engine.world.blockentity;

import net.openvoxel.engine.item.ItemFactory;
import net.openvoxel.engine.item.ItemLoader;
import net.openvoxel.engine.world.AbstractBlock;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.BlockType;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.Set;

/** Headless verification of block entities: lifecycle, filtering, persistence. */
public class BlockEntityTest {
    private static int failures = 0;

    private static void check(boolean cond, String what) {
        if (!cond) { failures++; System.out.println("FAIL: " + what); }
    }

    public static void main(String[] args) throws Exception {
        net.openvoxel.engine.item.TestItems.ensure();
        ItemLoader.registerBlockItems();

        // a bookshelf container: 6 slots, books only
        BlockEntityType shelfType = BlockEntityType.registerContainer(
                "bookshelf", 0, 6, Set.of("book"), "bookshelf");
        BlockEntityType.bindBlock(BlockType.STONE, "bookshelf"); // stand-in block for the test

        World world = new World(1L, new java.io.File("./be-test-world"));

        // ---- placement spawns the entity; replacement drops it ----
        world.setBlock(3, 100, 7, new AbstractBlock(BlockType.STONE));
        BlockEntity be = world.getBlockEntity(3, 100, 7);
        check(be instanceof ContainerBlockEntity, "placement spawns container entity");
        ContainerBlockEntity shelf = (ContainerBlockEntity) be;
        check(shelf.inventory().size() == 6, "container size from type");

        // ---- filtering lives in the inventory ----
        check(!shelf.inventory().set(0, ItemFactory.create("block:dirt").build()),
                "bookshelf rejects dirt");
        check(shelf.inventory().set(0, ItemFactory.create("book").name("Vol. 1").build()),
                "bookshelf takes a book");
        shelf.setCustomName("Old Library");

        // ---- dirty propagation: content change marks the chunk ----
        Chunk chunk = world.getChunk(0, 0);
        chunk.markClean();
        shelf.inventory().set(1, ItemFactory.create("book").build());
        check(chunk.isDirty(), "container edit marks chunk dirty");

        // ---- persistence through the chunk blob format ----
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        chunk.write(new DataOutputStream(bos));
        Chunk revived = new Chunk(0, 0);
        revived.read(new DataInputStream(new ByteArrayInputStream(bos.toByteArray())));
        BlockEntity re = revived.getBlockEntity(3, 100, 7);
        check(re instanceof ContainerBlockEntity, "entity survives save/load");
        ContainerBlockEntity reShelf = (ContainerBlockEntity) re;
        check("Old Library".equals(reShelf.customName()), "custom name persisted");
        check(reShelf.inventory().get(0) != null
                && "Vol. 1".equals(reShelf.inventory().get(0).displayName()),
                "container contents persisted");
        check(reShelf.inventory().acceptedTags().contains("book"), "filter survives reload");

        // ---- replacing the block kills the entity ----
        world.setBlock(3, 100, 7, new AbstractBlock(BlockType.DIRT));
        check(world.getBlockEntity(3, 100, 7) == null, "block replacement drops entity");

        // ---- old-format blob (sections only, no entity trailer) reads clean ----
        Chunk old = new Chunk(0, 0);
        ByteArrayOutputStream full = new ByteArrayOutputStream();
        old.write(new DataOutputStream(full));
        byte[] blob = full.toByteArray();
        // walk the section records to find where the entity trailer begins,
        // then cut it off — that's exactly a pre-block-entity save
        java.io.DataInputStream walk = new java.io.DataInputStream(new ByteArrayInputStream(blob));
        int sections = walk.readInt();
        int cut = 4;
        for (int i = 0; i < sections; i++) {
            int len = walk.readInt();
            walk.skipBytes(len);
            cut += 4 + len;
        }
        old = new Chunk(0, 0);
        old.read(new DataInputStream(new ByteArrayInputStream(blob, 0, cut)));
        check(old.blockEntities().isEmpty(), "old-format save: no entities, no error");

        if (failures > 0) {
            System.out.println(failures + " FAILURES");
            System.exit(1);
        }
        System.out.println("BlockEntityTest OK");
    }
}
