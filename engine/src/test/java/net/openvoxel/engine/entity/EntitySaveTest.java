package net.openvoxel.engine.entity;

import net.openvoxel.engine.world.World;

/**
 * Entity persistence round-trip: save a world holding a player entity,
 * reload into a fresh world over the same save dir, verify identity,
 * position, health, and that entity ids continue past restored ones.
 */
public final class EntitySaveTest {

    public static void main(String[] args) throws Exception {
        java.io.File dir = new java.io.File("target/entity-test-world");
        deleteRec(dir);

        World w1 = new World(42L, dir);
        PlayerEntity p = new PlayerEntity();
        p.uuid = "uuid-abc";
        p.username = "Steve";
        p.position.set(100.5f, 65f, -30.25f);
        p.yaw = 90f; p.pitch = -15f;
        p.health = 13.5f;
        w1.addEntity(p);
        int savedId = p.entityId;
        w1.saveEntities();

        World w2 = new World(42L, dir);
        w2.loadEntities();
        PlayerEntity r = w2.findPlayer("uuid-abc", "Steve");
        check("player restored", r != null);
        check("id preserved", r.entityId == savedId);
        check("position", Math.abs(r.position.x - 100.5f) < 1e-4
                && Math.abs(r.position.y - 65f) < 1e-4
                && Math.abs(r.position.z - (-30.25f)) < 1e-4);
        check("yaw/pitch", Math.abs(r.yaw - 90f) < 1e-4 && Math.abs(r.pitch - (-15f)) < 1e-4);
        check("health", Math.abs(r.health - 13.5f) < 1e-4 && !r.dead);
        check("username", "Steve".equals(r.username));

        // Inventory + hands round-trip through entities.dat.
        net.openvoxel.engine.item.ItemLoader.loadDefaults();
        net.openvoxel.engine.item.ItemLoader.registerBlockItems();
        PlayerEntity p2 = new PlayerEntity();
        p2.uuid = "uuid-inv";
        p2.username = "Carrier";
        p2.inventory().setSilently(3, net.openvoxel.engine.item.ItemFactory
                .create("book").name("Kept Book").build());
        p2.setMainHand(net.openvoxel.engine.item.ItemFactory
                .create("block:stone").count(12).build());
        w1.addEntity(p2);
        w1.saveEntities();
        World w3 = new World(42L, dir);
        w3.loadEntities();
        PlayerEntity ri = w3.findPlayer("uuid-inv", "Carrier");
        check("inventory holder restored", ri != null);
        check("inventory slot restored", ri.inventory().get(3) != null
                && "Kept Book".equals(ri.inventory().get(3).displayName()));
        check("main hand restored", ri.mainHand() != null
                && ri.mainHand().count() == 12);
        check("off hand empty", ri.offHand() == null);

        // Ground drops persist too (ItemEntity).
        net.openvoxel.engine.entity.ItemEntity drop = new net.openvoxel.engine.entity.ItemEntity(
                net.openvoxel.engine.item.ItemFactory.create("book").name("Dropped").count(3).build());
        drop.position.set(5.5, 64.0, -2.5);
        drop.age = 42;
        w1.addEntity(drop);
        w1.saveEntities();
        World w4 = new World(42L, dir);
        w4.loadEntities();
        net.openvoxel.engine.entity.ItemEntity rd = null;
        for (net.openvoxel.engine.entity.Entity ent : w4.entities()) {
            if (ent instanceof net.openvoxel.engine.entity.ItemEntity) {
                rd = (net.openvoxel.engine.entity.ItemEntity) ent;
            }
        }
        check("drop restored", rd != null);
        check("drop stack restored", rd.stack().count() == 3
                && "Dropped".equals(rd.stack().displayName()));
        check("drop age restored", rd.age == 42);

        // Merge semantics: stackable drops combine, capped at maxStack.
        net.openvoxel.engine.entity.ItemEntity a = new net.openvoxel.engine.entity.ItemEntity(
                net.openvoxel.engine.item.ItemFactory.create("block:stone").count(60).build());
        net.openvoxel.engine.entity.ItemEntity b = new net.openvoxel.engine.entity.ItemEntity(
                net.openvoxel.engine.item.ItemFactory.create("block:stone").count(10).build());
        check("merge leftover", a.tryMerge(b) == 6 && a.stack().count() == 64);
        net.openvoxel.engine.entity.ItemEntity c = new net.openvoxel.engine.entity.ItemEntity(
                net.openvoxel.engine.item.ItemFactory.create("book").name("X").build());
        net.openvoxel.engine.entity.ItemEntity d = new net.openvoxel.engine.entity.ItemEntity(
                net.openvoxel.engine.item.ItemFactory.create("book").name("Y").build());
        check("named stacks don't merge", c.tryMerge(d) == 1);

        // New entities must not collide with restored ids.
        PlayerEntity fresh = new PlayerEntity();
        w2.addEntity(fresh);
        check("id continues past restored", fresh.entityId > savedId);

        // Username fallback when the session has no uuid.
        check("username fallback", w2.findPlayer("", "steve") == r);
        check("unknown player", w2.findPlayer("nope", "Nope") == null);

        deleteRec(dir);
        System.out.println("EntitySaveTest: all checks passed");
    }

    private static void deleteRec(java.io.File f) {
        if (!f.exists()) return;
        if (f.isDirectory()) {
            java.io.File[] kids = f.listFiles();
            if (kids != null) for (java.io.File k : kids) deleteRec(k);
        }
        f.delete();
    }

    private static void check(String name, boolean ok) {
        if (!ok) {
            System.out.println("FAIL: " + name);
            System.exit(1);
        }
    }
}
