import net.openvoxel.engine.character.CustomModel;
import net.openvoxel.engine.character.ModelAnimation;

/**
 * Headless test: a .bbmodel with a bone animation parses, the track binds
 * to the group (by uuid), and keyframes interpolate correctly.
 */
public class ModelAnimationTest {
    static int pass = 0, fail = 0;
    static void check(boolean ok, String what) {
        if (ok) { pass++; System.out.println("  PASS " + what); }
        else    { fail++; System.out.println("  FAIL " + what); }
    }

    public static void main(String[] a) {
        // Minimal .bbmodel: 3 stacked cubes (min height 32u) in a "hat" group
        // with a rotation animation: 0deg at t=0, 90deg Y at t=1, loop.
        String json =
            "{" +
            "\"meta\": {\"format_version\": \"5.0\"}," +
            "\"name\": \"animtest\"," +
            "\"resolution\": {\"width\": 64, \"height\": 64}," +
            "\"elements\": [" +
            "{\"uuid\": \"c1\", \"name\": \"body\", \"box_uv\": true," +
            "\"from\": [-4, 0, -4], \"to\": [4, 32, 4], \"uv_offset\": [0, 0]}," +
            "{\"uuid\": \"c2\", \"name\": \"hat\", \"box_uv\": true," +
            "\"from\": [-5, 32, -5], \"to\": [5, 33, 5], \"uv_offset\": [32, 0]}" +
            "]," +
            "\"outliner\": [" +
            "{\"uuid\": \"g-body\", \"name\": \"body\", \"origin\": [0, 0, 0]," +
            "\"children\": [\"c1\"]}," +
            "{\"uuid\": \"g-hat\", \"name\": \"hat\", \"origin\": [0, 32, 0]," +
            "\"children\": [\"c2\"]}" +
            "]," +
            "\"animations\": [" +
            "{\"uuid\": \"a1\", \"name\": \"spin\", \"loop\": \"loop\", \"length\": 1.0," +
            "\"animators\": {" +
            "\"g-hat\": {\"name\": \"hat\", \"keyframes\": {" +
            "\"rotation\": [" +
            "{\"channel\": \"rotation\", \"time\": 0, \"values\": [0, 0, 0]}," +
            "{\"channel\": \"rotation\", \"time\": 1, \"values\": [0, 90, 0]}" +
            "]," +
            "\"position\": [" +
            "{\"channel\": \"position\", \"time\": 0, \"values\": [0, 0, 0]}," +
            "{\"channel\": \"position\", \"time\": 1, \"values\": [0, 2, 0]}" +
            "]" +
            "}}" +
            "}}" +
            "]" +
            "}";

        CustomModel.Loaded loaded = CustomModel.parse(json);
        check(loaded != null, "model parses");
        if (loaded == null) { summary(); return; }

        check(loaded.animations.size() == 1, "one animation parsed");
        if (loaded.animations.isEmpty()) { summary(); return; }
        ModelAnimation anim = loaded.animations.get(0);
        check("spin".equals(anim.name), "animation name");
        check(anim.loop, "animation loops");
        check(Math.abs(anim.length - 1.0f) < 1e-4, "animation length");

        // The hat part must carry the group uuid for binding.
        String hatUuid = null;
        for (var p : loaded.data.parts)
            if ("hat".equals(p.name)) hatUuid = p.uuid;
        check("g-hat".equals(hatUuid), "hat part carries group uuid");

        // Sampling: t=0 -> identity, t=0.5 -> halfway, t=2 (loop) -> same as t=0.
        float[] rot = new float[3], pos = new float[3], scl = {1f, 1f, 1f};
        check(anim.sample(hatUuid, "hat", 0f, rot, pos, scl)
                && rot[1] == 0f && pos[1] == 0f, "t=0 identity");
        check(anim.sample(hatUuid, "hat", 0.5f, rot, pos, scl)
                && Math.abs(rot[1] - 45f) < 1e-3
                && Math.abs(pos[1] - 1f) < 1e-3, "t=0.5 interpolates halfway");
        check(anim.sample(hatUuid, "hat", anim.wrapTime(2f), rot, pos, scl)
                && Math.abs(rot[1]) < 1e-3, "t=2 loops back to identity");

        // Unrelated bone: no track, sample returns false.
        check(!anim.sample("g-body", "body", 0.5f, rot, pos, scl),
                "body has no track");

        // Clamp: past the end (non-loop) holds the last keyframe.
        ModelAnimation oneShot = ModelAnimation.parse(java.util.Map.of(
                "name", "oneshot", "length", 1.0,
                "animators", java.util.Map.of("g-hat", java.util.Map.of(
                        "name", "hat",
                        "keyframes", java.util.Map.of("rotation", java.util.List.of(
                                java.util.Map.of("time", 0, "values", java.util.List.of(0, 0, 0)),
                                java.util.Map.of("time", 1, "values", java.util.List.of(0, 90, 0))))))));
        check(oneShot != null && !oneShot.loop, "one-shot parses, no loop");
        if (oneShot != null) {
            oneShot.sample(hatUuid, "hat", 5f, rot, pos, scl);
            check(Math.abs(rot[1] - 90f) < 1e-3, "past end holds last keyframe");
        }

        summary();
    }

    static void summary() {
        System.out.println("ModelAnimationTest: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
