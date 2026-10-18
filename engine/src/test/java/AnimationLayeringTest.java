import net.openvoxel.engine.character.CustomModel;
import net.openvoxel.engine.character.ModelAnimation;
import net.openvoxel.engine.character.PlayerRenderer;

import java.lang.reflect.Field;
import java.util.List;

/**
 * Headless test for the animation state-binding + base-layer semantics:
 * reserved "animation" key plays CONCURRENTLY with state animations,
 * state names resolve by normalized name, and a state-named animation is
 * never picked as the base layer.
 */
public class AnimationLayeringTest {
    static int pass = 0, fail = 0;
    static void check(boolean ok, String what) {
        if (ok) { pass++; System.out.println("  PASS " + what); }
        else    { fail++; System.out.println("  FAIL " + what); }
    }

    /** One animation object: rotation channel on g-body, 0->90 deg over 1s. */
    static String anim(String name, boolean loop) {
        return "{\"uuid\": \"a-" + name + "\", \"name\": \"" + name + "\"," +
                "\"loop\": \"" + (loop ? "loop" : "once") + "\", \"length\": 1.0," +
                "\"animators\": {\"g-body\": {\"name\": \"body\", \"keyframes\": {" +
                "\"rotation\": [" +
                "{\"channel\": \"rotation\", \"time\": 0, \"values\": [0, 0, 0]}," +
                "{\"channel\": \"rotation\", \"time\": 1, \"values\": [0, 90, 0]}" +
                "]}}}}";
    }

    // Minimal valid model: one tall cube (meets the 32u min-height envelope)
    // with three animations: reserved base key, state name, alias state name.
    static final String MODEL =
        "{\"meta\": {\"format_version\": \"5.0\"}," +
        "\"name\": \"layer\"," +
        "\"resolution\": {\"width\": 64, \"height\": 64}," +
        "\"elements\": [" +
        "{\"uuid\": \"c1\", \"name\": \"body\", \"box_uv\": true," +
        " \"from\": [-4, 0, -4], \"to\": [4, 32, 4], \"uv_offset\": [0, 0]}" +
        "]," +
        "\"outliner\": [" +
        "{\"uuid\": \"g-body\", \"name\": \"body\", \"origin\": [0, 0, 0]," +
        " \"children\": [\"c1\"]}" +
        "]," +
        "\"animations\": [" +
        anim("animation", true) + "," +
        anim("idle", true) + "," +
        anim("Walk", false) +
        "]}";

    public static void main(String[] a) throws Exception {
        CustomModel.Loaded loaded = CustomModel.parse(MODEL);
        check(loaded != null, "model parses");
        if (loaded == null) { summary(); return; }
        List<ModelAnimation> anims = loaded.animations;
        check(anims.size() == 3, "three animations parsed");

        PlayerRenderer r = new PlayerRenderer();
        setAnims(r, anims);
        check(r.baseAnimationIndex() == 0, "\"animation\" key resolves as base (index 0)");

        // A model with ONLY state-named animations: no base layer.
        PlayerRenderer r2 = new PlayerRenderer();
        setAnims(r2, List.of(anims.get(1), anims.get(2)));
        check(r2.baseAnimationIndex() == -1, "no non-state anim -> no base layer");

        // A model with only a random-named (non-state) animation: it
        // becomes the base layer — pre-binding legacy behavior.
        PlayerRenderer r3 = new PlayerRenderer();
        CustomModel.Loaded flail = CustomModel.parse(
                MODEL.replace("\"animations\": [" + anim("animation", true) + "," + anim("idle", true) + "," + anim("Walk", false) + "]",
                        "\"animations\": [" + anim("flail", true) + "]"));
        check(flail != null && flail.animations.size() == 1, "flail-only model parses");
        if (flail != null) setAnims(r3, flail.animations);
        check(r3.baseAnimationIndex() == 0, "lone non-state anim becomes base");

        summary();
    }

    static void setAnims(PlayerRenderer r, List<ModelAnimation> anims) throws Exception {
        Field f = PlayerRenderer.class.getDeclaredField("animations");
        f.setAccessible(true);
        f.set(r, anims);
    }

    static void summary() {
        System.out.println("AnimationLayeringTest: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
