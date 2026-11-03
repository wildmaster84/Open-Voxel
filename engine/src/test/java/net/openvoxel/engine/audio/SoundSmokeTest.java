package net.openvoxel.engine.audio;

import org.lwjgl.openal.AL10;

/** Manual smoke test: registry, FLAC decode, OpenAL play. Run via tools script. */
public final class SoundSmokeTest {
    public static void main(String[] args) throws Exception {
        System.out.println("[test] defs registered: " + SoundDefinition.count());
        SoundDefinition d = SoundDefinition.get("block.stone.break");
        if (d == null) throw new AssertionError("block.stone.break missing");
        System.out.println("[test] block.stone.break -> files=" + d.files
                + " cat=" + d.category + " vol=" + d.volume);

        // Inheritance: gravel break = generic break detuned, files inherited.
        SoundDefinition ov = SoundDefinition.get("block.gravel.break");
        if (ov == null) throw new AssertionError("block.gravel.break missing");
        if (Math.abs(ov.pitch - 0.85f) > 1e-6 || !ov.files.contains("stone_break"))
            throw new AssertionError("inheritance broken: pitch=" + ov.pitch
                    + " files=" + ov.files);
        System.out.println("[test] override block.gravel.break -> pitch=" + ov.pitch
                + " files(inherited)=" + ov.files);

        // Fallback: water has no defs of its own -> generic block.break.
        SoundDefinition fb = SoundDefinition.get("block.water.break");
        if (fb == null) throw new AssertionError("fallback failed for block.water.break");
        System.out.println("[test] fallback block.water.break -> resolved id=" + fb.id
                + " files=" + fb.files);

        // Decode all registered files once — catches bad FLACs early.
        int decoded = 0;
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (String id : new String[]{"block.stone.step", "block.stone.break",
                "block.grass.step", "block.wood.place", "ui.click", "block.glass.break"}) {
            SoundDefinition def = SoundDefinition.get(id);
            for (String f : def.files) ids.add(f);
        }
        for (String f : ids) {
            int b = decodeViaEngine(f);
            if (b < 0) throw new AssertionError("decode failed: " + f);
            decoded++;
        }
        System.out.println("[test] decoded " + decoded + " FLACs to OpenAL buffers");

        // Play one globally, let it finish, check for AL errors.
        SoundEngine.playGlobal("block.stone.break");
        // update() needs a Camera; instead poll the queue directly via a
        // null-camera call would NPE — so drain through the public path:
        // playGlobal queued; simulate the render-thread drain.
        java.lang.reflect.Field pend = SoundEngine.class.getDeclaredField("PENDING");
        pend.setAccessible(true);
        Object q = pend.get(null);
        java.lang.reflect.Method poll = q.getClass().getMethod("poll");
        java.lang.reflect.Method start = SoundEngine.class.getDeclaredMethod("startPlay",
                Class.forName("net.openvoxel.engine.audio.SoundEngine$PlayReq"));
        start.setAccessible(true);
        Object req;
        while ((req = poll.invoke(q)) != null) start.invoke(null, req);
        Thread.sleep(600);
        int err = AL10.alGetError();
        System.out.println("[test] played, AL error = 0x" + Integer.toHexString(err)
                + (err == 0 ? " (clean)" : " ***"));
        SoundEngine.destroy();
        System.out.println("[test] OK");
        System.exit(err == 0 ? 0 : 1);
    }

    private static int decodeViaEngine(String file) throws Exception {
        java.lang.reflect.Method m = SoundEngine.class.getDeclaredMethod("getBuffer", String.class);
        m.setAccessible(true);
        return (Integer) m.invoke(null, file);
    }
}
