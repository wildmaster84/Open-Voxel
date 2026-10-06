package engine.entity;

import engine.world.World;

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
