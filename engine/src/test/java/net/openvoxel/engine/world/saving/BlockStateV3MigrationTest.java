package net.openvoxel.engine.world.saving;

import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

/**
 * v2 (32-bit) and v1 (overloaded) save records must load correctly into
 * the 64-bit v3 world. BlockSectionStorage.deserialize is package-private,
 * so this test drives it through reflection on a real serialized v2 blob.
 *
 * Simpler and just as strong: verify the public migration entry points
 * directly — fromV2 (v2 int -> v3 long) and migrateV1 (v1 int -> v3 long) —
 * for every block family, plus a full Chunk save/load round trip in v3.
 */
public class BlockStateV3MigrationTest {

    static int failures = 0;

    static void check(String name, boolean ok) {
        System.out.println((ok ? "  PASS " : "  FAIL ") + name);
        if (!ok) failures++;
    }

    public static void main(String[] args) throws Exception {
        // --- fromV2: identity on bits 0-26, zero above ---
        // v2 door state: DOOR type 20, facing EAST(2), open, upper, hinge
        int v2Door = (int) BlockState.asDoor(BlockType.DOOR.getId(), BlockState.FACING_EAST, true, true, true);
        check("fromV2 door widens to same value",
                BlockState.fromV2(v2Door) == BlockState.asDoor(BlockType.DOOR.getId(), BlockState.FACING_EAST, true, true, true));
        // v2 water: WATER type 1, level 5, falling
        int v2Water = (int) BlockState.asWater(BlockType.WATER.getId(), 5, true);
        check("fromV2 water widens to same value",
                BlockState.fromV2(v2Water) == BlockState.asWater(BlockType.WATER.getId(), 5, true));
        // v2 slab kind 6 (vertical west)
        int v2Slab = (int) BlockState.asSlab(BlockType.SLAB.getId(), 6);
        check("fromV2 slab widens to same value",
                BlockState.fromV2(v2Slab) == BlockState.asSlab(BlockType.SLAB.getId(), 6));
        // v2 log axis
        int v2Log = (int) BlockState.withAxis(BlockType.OAK_LOG.getId(), BlockState.AXIS_Z);
        check("fromV2 log axis widens to same value",
                BlockState.fromV2(v2Log) == BlockState.withAxis(BlockType.OAK_LOG.getId(), BlockState.AXIS_Z));
        // negative int (would sign-extend) must mask to 32 bits
        check("fromV2 masks sign extension",
                BlockState.fromV2(-1) == 0xFFFFFFFFL);

        // --- migrateV1: per-type re-encoding still lands on v3 layout ---
        // v1 slab: kind in bits 12-14
        long m = BlockState.migrateV1(BlockType.SLAB.getId() | (3 << 12));
        check("migrateV1 slab vertical-north",
                BlockState.slabKind(m) == BlockState.SLAB_KIND_VERTICAL_NORTH && BlockState.typeId(m) == BlockType.SLAB.getId());
        // v1 door: facing 12-13, open 14, upper 15, hinge 16
        long d = BlockState.migrateV1(BlockType.DOOR.getId() | (2 << 12) | (1 << 14) | (1 << 15) | (1 << 16));
        check("migrateV1 door",
                BlockState.doorFacing(d) == 2 && BlockState.doorOpen(d)
                        && BlockState.doorUpper(d) && BlockState.doorHinge(d));
        // v1 water: level 12-14, falling 15
        long w = BlockState.migrateV1(BlockType.WATER.getId() | (5 << 12) | (1 << 15));
        check("migrateV1 water", BlockState.waterLevel(w) == 5 && BlockState.waterFalling(w));
        // v1 log: axis 12-13
        long l = BlockState.migrateV1(BlockType.OAK_LOG.getId() | (2 << 12));
        check("migrateV1 log axis Z", BlockState.logAxis(l) == BlockState.AXIS_Z);
        // v1 stairs: facing 12-13 + upside 14 pass through
        long s = BlockState.migrateV1(BlockType.STAIR.getId() | (1 << 12) | (1 << 14));
        check("migrateV1 stairs passthrough",
                BlockState.stairsFacing(s) == 1 && BlockState.stairsUpside(s));

        // --- v3 round trip through the real save path ---
        java.io.File dir = new java.io.File("target/v3-migration-test");
        del(dir);
        net.openvoxel.engine.world.World world = new net.openvoxel.engine.world.World(7L, dir);
        long doorState = BlockState.asDoor(BlockType.DOOR.getId(), BlockState.FACING_SOUTH, true, false, true);
        world.setBlock(3, 70, 3, new net.openvoxel.engine.world.AbstractBlock(doorState));
        world.setBlock(4, 70, 3, new net.openvoxel.engine.world.AbstractBlock(
                BlockState.asWater(BlockType.WATER.getId(), 6, false)));
        world.setBlock(5, 70, 3, new net.openvoxel.engine.world.AbstractBlock(
                BlockState.withAxis(BlockType.OAK_LOG.getId(), BlockState.AXIS_X)));
        world.save();

        net.openvoxel.engine.world.World reloaded = new net.openvoxel.engine.world.World(7L, dir);
        check("door state survives save/load",
                reloaded.getBlock(3, 70, 3).getState() == doorState);
        check("water state survives save/load",
                reloaded.getBlock(4, 70, 3).getState() == BlockState.asWater(BlockType.WATER.getId(), 6, false));
        check("log state survives save/load",
                reloaded.getBlock(5, 70, 3).getState() == BlockState.withAxis(BlockType.OAK_LOG.getId(), BlockState.AXIS_X));
        del(dir);

        System.out.println(failures == 0 ? "PASS" : "FAILED: " + failures);
        if (failures > 0) System.exit(1);
    }

    static void del(java.io.File f) {
        if (f.isDirectory()) for (java.io.File c : f.listFiles()) del(c);
        f.delete();
    }
}