package net.openvoxel.engine.character;

import net.openvoxel.engine.util.Json;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A BlockBench bone animation: keyframed rotation/position/scale tracks per
 * bone (group), linearly interpolated, played against a wall clock. Parsed
 * from the "animations" array of a .bbmodel; the renderer binds tracks to
 * model parts by group uuid (fallback: normalized bone name).
 *
 * Caps (same contract as the auth server): 64 keyframes per channel,
 * 30s max length. Values are clamped rather than rejected so one weird
 * keyframe can't break a whole animation.
 */
public final class ModelAnimation {
    private static final int MAX_KEYFRAMES = 64;
    private static final float MAX_LENGTH = 30f;
    private static final float MAX_POS_UNITS = 8f;   // position offset, model units
    private static final float MAX_ROT_DEG = 360f;
    private static final float MIN_SCALE = 0.25f, MAX_SCALE = 4f;

    public final String name;
    public final float length; // seconds
    public final boolean loop;

    /** group uuid OR normalized bone name -> [rotation, position, scale]. */
    private final Map<String, Channel[]> tracks = new HashMap<>();

    private ModelAnimation(String name, float length, boolean loop) {
        this.name = name; this.length = length; this.loop = loop;
    }

    public static final class Channel {
        final float[] times;
        final float[][] values; // [keyframe][3]

        Channel(float[] times, float[][] values) {
            this.times = times; this.values = values;
        }

        /** Linear sample into out[3]; clamped outside the keyframe range. */
        void eval(float t, float[] out) {
            int n = times.length;
            if (n == 0) { out[0] = out[1] = out[2] = 0f; return; }
            if (t <= times[0]) { set(values[0], out); return; }
            if (t >= times[n - 1]) { set(values[n - 1], out); return; }
            int i = 0;
            while (times[i + 1] < t) i++;
            float a = times[i], b = times[i + 1];
            float f = b > a ? (t - a) / (b - a) : 0f;
            for (int c = 0; c < 3; c++)
                out[c] = values[i][c] + (values[i + 1][c] - values[i][c]) * f;
        }

        private static void set(float[] v, float[] out) {
            out[0] = v[0]; out[1] = v[1]; out[2] = v[2];
        }
    }

    /**
     * Parses one BlockBench animation object. Returns null on structural
     * problems (bad length, no usable tracks) — soft failure, model still
     * loads without animation.
     */
    public static ModelAnimation parse(Map<String, Object> anim) {
        if (anim == null) return null;
        float length = (float) Json.num(anim.get("length"), 0);
        if (!(length > 0) || length > MAX_LENGTH) return null;
        String loopMode = Json.str(anim.get("loop"));
        ModelAnimation a = new ModelAnimation(Json.str(anim.get("name")),
                length, "loop".equals(loopMode));

        Map<String, Object> animators = Json.obj(anim.get("animators"));
        if (animators == null || animators.isEmpty()) return null;
        for (Map.Entry<String, Object> e : animators.entrySet()) {
            Map<String, Object> bone = Json.obj(e.getValue());
            if (bone == null) continue;
            Channel[] ch = new Channel[3];
            // BlockBench 4: keyframes is an object {rotation: [...], position: [...], ...}.
            // BlockBench 5: keyframes is a FLAT ARRAY of {channel, data_points, time}
            // entries. Support both.
            Map<String, Object> kfsObj = Json.obj(bone.get("keyframes"));
            if (kfsObj != null) {
                ch[0] = parseChannel(Json.arr(kfsObj.get("rotation")), 0);
                ch[1] = parseChannel(Json.arr(kfsObj.get("position")), 1);
                ch[2] = parseChannel(Json.arr(kfsObj.get("scale")), 2);
            } else {
                List<Object> kfsArr = Json.arr(bone.get("keyframes"));
                if (kfsArr != null) {
                    List<Object> rot = new java.util.ArrayList<>(),
                                 pos = new java.util.ArrayList<>(),
                                 scl = new java.util.ArrayList<>();
                    for (Object ko : kfsArr) {
                        Map<String, Object> kf = Json.obj(ko);
                        if (kf == null) continue;
                        String chan = Json.str(kf.get("channel"));
                        if ("rotation".equals(chan)) rot.add(kf);
                        else if ("position".equals(chan)) pos.add(kf);
                        else if ("scale".equals(chan)) scl.add(kf);
                    }
                    ch[0] = parseChannel(rot, 0);
                    ch[1] = parseChannel(pos, 1);
                    ch[2] = parseChannel(scl, 2);
                }
            }
            if (ch[0] == null && ch[1] == null && ch[2] == null) continue;
            a.tracks.put(e.getKey(), ch);
            // Name-based fallback binding (groups are matched by uuid first).
            String boneName = Json.str(bone.get("name"));
            if (boneName != null)
                a.tracks.putIfAbsent(ModelData.normalizeName(boneName), ch);
        }
        return a.tracks.isEmpty() ? null : a;
    }

    /**
     * Reads a keyframe's x/y/z. BlockBench 4 emits "values": [x,y,z] (numbers);
     * BlockBench 5 emits "data_points": [{x,y,z}] with STRING values ("0", "-180").
     * Molang expressions (non-numeric strings) fail the parse and the keyframe
     * is skipped.
     */
    private static boolean readValues(Map<String, Object> kf, float[] out) {
        List<Object> v = Json.arr(kf.get("values"));
        if (v != null && v.size() == 3) {
            for (int i = 0; i < 3; i++) {
                Object o = v.get(i);
                if (o instanceof Number) out[i] = ((Number) o).floatValue();
                else return false;
            }
            return true;
        }
        List<Object> dps = Json.arr(kf.get("data_points"));
        if (dps != null && !dps.isEmpty()) {
            Map<String, Object> dp = Json.obj(dps.get(0));
            if (dp == null) return false;
            String[] axes = {"x", "y", "z"};
            for (int i = 0; i < 3; i++) {
                Object o = dp.get(axes[i]);
                if (o instanceof Number) { out[i] = ((Number) o).floatValue(); continue; }
                String s = Json.str(o);
                if (s == null) return false;
                try { out[i] = Float.parseFloat(s.trim()); }
                catch (NumberFormatException e) { return false; } // Molang
            }
            return true;
        }
        return false;
    }
    /** kind 0=rotation(deg) 1=position(units) 2=scale. */
    private static Channel parseChannel(List<Object> kfs, int kind) {
        if (kfs == null || kfs.isEmpty()) return null;
        List<Float> times = new ArrayList<>();
        List<float[]> vals = new ArrayList<>();
        for (Object ko : kfs) {
            Map<String, Object> kf = Json.obj(ko);
            if (kf == null) continue;
            float t = (float) Json.num(kf.get("time"), -1);
            if (t < 0) continue;
            float[] xyz = new float[3];
            if (!readValues(kf, xyz)) continue; // Molang/unsupported — skip keyframe
            switch (kind) {
                case 0:
                    for (int i = 0; i < 3; i++)
                        xyz[i] = Math.max(-MAX_ROT_DEG, Math.min(MAX_ROT_DEG, xyz[i]));
                    break;
                case 1:
                    for (int i = 0; i < 3; i++)
                        xyz[i] = Math.max(-MAX_POS_UNITS, Math.min(MAX_POS_UNITS, xyz[i]));
                    break;
                default:
                    for (int i = 0; i < 3; i++)
                        xyz[i] = Math.max(MIN_SCALE, Math.min(MAX_SCALE, xyz[i]));
                    break;
            }
            times.add(t); vals.add(xyz);
            if (times.size() >= MAX_KEYFRAMES) break;
        }
        if (times.isEmpty()) return null;
        // Sort by time (BlockBench usually emits sorted, but don't trust it).
        Integer[] idx = new Integer[times.size()];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        java.util.Arrays.sort(idx, (x, y) -> Float.compare(times.get(x), times.get(y)));
        float[] tArr = new float[idx.length];
        float[][] vArr = new float[idx.length][];
        for (int i = 0; i < idx.length; i++) {
            tArr[i] = times.get(idx[i]);
            vArr[i] = vals.get(idx[i]);
        }
        return new Channel(tArr, vArr);
    }

    /**
     * Samples the track for a bone into rot/pos/scale (each float[3],
     * pre-filled with identity: 0/0/(1,1,1)). Returns false if the bone has
     * no track (caller keeps identity).
     */
    public boolean sample(String groupUuid, String boneName, float time,
                          float[] rot, float[] pos, float[] scale) {
        Channel[] ch = groupUuid != null ? tracks.get(groupUuid) : null;
        if (ch == null && boneName != null)
            ch = tracks.get(ModelData.normalizeName(boneName));
        if (ch == null) return false;
        if (ch[0] != null) ch[0].eval(time, rot);
        if (ch[1] != null) ch[1].eval(time, pos);
        if (ch[2] != null) ch[2].eval(time, scale);
        return true;
    }

    /** Loop time or clamp to [0, length]. */
    public float wrapTime(float t) {
        if (t < 0) t = 0;
        if (loop && length > 0) return t % length;
        return Math.min(t, length);
    }
}
