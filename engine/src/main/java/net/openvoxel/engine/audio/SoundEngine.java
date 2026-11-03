package net.openvoxel.engine.audio;

import net.openvoxel.engine.Settings;
import net.openvoxel.engine.nbt.NbtCompound;
import net.openvoxel.engine.rendering.Camera;

import org.joml.Matrix4f;
import org.lwjgl.openal.AL;
import org.lwjgl.openal.ALC;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.AL10;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.DoubleSupplier;

/**
 * OpenAL-based positional sound engine, driven entirely by
 * {@link SoundDefinition} JSON (the pattern ParticleEngine uses).
 *
 * <ul>
 *  <li>FLAC files under {@code resources/sounds/flac/} are decoded once
 *      (Java Sound SPI) into mono 16-bit OpenAL buffers, cached per file.</li>
 *  <li>A pool of {@value #MAX_SOURCES} voices; plays steal the oldest
 *      finished voice, then the oldest active non-loop.</li>
 *  <li>Categories (block / entity / ui / music / ambient) each have a gain;
 *      the master gain comes from Settings.volume (the settings slider).</li>
 *  <li>Thread-safe: play() from any thread (net thread block updates, UI
 *      thread clicks) queue requests; update() on the render thread drains
 *      them — same contract as ParticleEngine.</li>
 *  <li>No audio device → disabled mode: every call is a no-op, the game
 *      runs silent but never crashes.</li>
 * </ul>
 *
 * NBT attachment (mirrors ParticleEngine.ambientFromNbt): anything with an
 * NbtCompound can carry a {@code "sounds"} tag —
 * {@code "sounds": "portal_hum"} or
 * {@code "sounds": {"id": "portal_hum", "rate": 0.5, "volume": 0.8}}.
 * Rate &gt; 0 re-plays the def rate×/sec; rate 0 (or a loop def) attaches a
 * looping voice keyed by the caller's stable key, auto-stopped once the
 * source stops ticking it (see ambientFromNbt).
 */
public final class SoundEngine {
    private static final int MAX_SOURCES = 32;

    private static long device;
    private static long context;
    private static boolean enabled;
    private static boolean initialized;
    private static int[] sources;
    /** Pool sources not currently owned by an Active. */
    private static final Deque<Integer> FREE = new ArrayDeque<>();

    /** file name (no .flac) -> OpenAL buffer id. */
    private static final Map<String, Integer> BUFFERS = new HashMap<>();
    /** files that failed to decode — don't retry every play. */
    private static final Map<String, String> BAD = new HashMap<>();

    // ---- category gains (master comes from Settings.volume) ----
    private static final String[] CATEGORIES = {"block", "entity", "ui", "music", "ambient"};
    private static final Map<String, Float> CATEGORY_GAIN = new HashMap<>();
    static {
        for (String c : CATEGORIES) CATEGORY_GAIN.put(c, 1f);
    }

    private static final class PlayReq {
        final SoundDefinition def;
        final double x, y, z;
        final boolean global;
        final DoubleSupplier follow;   // null = static position
        final float volumeMul;
        final String ambientKey;       // non-null = looping NBT ambient voice
        PlayReq(SoundDefinition def, double x, double y, double z, boolean global,
                DoubleSupplier follow, float volumeMul, String ambientKey) {
            this.def = def; this.x = x; this.y = y; this.z = z;
            this.global = global; this.follow = follow;
            this.volumeMul = volumeMul; this.ambientKey = ambientKey;
        }
    }
    private static final ConcurrentLinkedQueue<PlayReq> PENDING = new ConcurrentLinkedQueue<>();

    private static final class Active {
        int source;
        SoundDefinition def;
        float baseGain;          // def.volume * jitter * volumeMul
        DoubleSupplier follow;  // null = static
        String ambientKey;      // for NBT loop voices
        long lastSeenNanos;     // for ambient loop auto-cleanup
    }
    private static final List<Active> ACTIVE = new ArrayList<>();
    /** ambient key -> Active, for loop voices attached via NBT. */
    private static final Map<String, Active> AMBIENT_LOOPS = new HashMap<>();

    private static final java.util.Random RAND = new java.util.Random();

    private SoundEngine() {}

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    /** Idempotent; safe to call from anywhere (first use initializes). */
    private static void init() {
        if (initialized) return;
        initialized = true;
        try {
            device = ALC10.alcOpenDevice((ByteBuffer) null);
            if (device == 0L) throw new IllegalStateException("no default audio device");
            context = ALC10.alcCreateContext(device, (IntBuffer) null);
            ALC10.alcMakeContextCurrent(context);
            AL.createCapabilities(ALC.createCapabilities(device));
            // No Doppler (block-world feel), inverse-clamped distance model.
            AL10.alDopplerVelocity(0f);
            AL10.alDopplerFactor(0f);
            AL10.alDistanceModel(AL10.AL_INVERSE_DISTANCE_CLAMPED);
            sources = new int[MAX_SOURCES];
            for (int i = 0; i < MAX_SOURCES; i++) {
                sources[i] = AL10.alGenSources();
                int err = AL10.alGetError();
                if (err != AL10.AL_NO_ERROR) {
                    sources = java.util.Arrays.copyOf(sources, i);
                    break;
                }
                FREE.add(sources[i]);
            }
            enabled = !FREE.isEmpty();
            System.out.println("[audio] OpenAL ready (" + sources.length + " voices)");
        } catch (Throwable t) {
            enabled = false;
            System.out.println("[audio] disabled — no audio device: " + t);
        }
    }

    public static void destroy() {
        if (!initialized || device == 0L) return;
        try {
            for (Active a : ACTIVE) AL10.alSourceStop(a.source);
            for (int s : sources) AL10.alDeleteSources(s);
            for (int b : BUFFERS.values()) AL10.alDeleteBuffers(b);
            ALC10.alcMakeContextCurrent(0L);
            if (context != 0L) ALC10.alcDestroyContext(context);
            if (device != 0L) ALC10.alcCloseDevice(device);
        } catch (Throwable ignored) {
        }
        enabled = false;
        context = 0L;
        device = 0L;
    }

    /** True if audio is live (debug overlay). */
    public static boolean available() {
        init();
        return enabled;
    }

    /** Per-category mixer (settings screen). 1 = full. */
    public static void setCategoryVolume(String category, float gain) {
        CATEGORY_GAIN.put(category, Math.max(0f, gain));
    }

    // ------------------------------------------------------------------
    // Playing (any thread)
    // ------------------------------------------------------------------

    /** Positional one-shot at a world position. */
    public static void play(String id, double x, double y, double z) {
        play(id, x, y, z, 1f);
    }

    public static void play(String id, double x, double y, double z, float volumeMul) {
        SoundDefinition def = SoundDefinition.get(id);
        if (def == null) return;
        PENDING.add(new PlayReq(def, x, y, z, false, null, volumeMul, null));
    }

    /** Non-positional (UI clicks, music): relative to the listener. */
    public static void playGlobal(String id) {
        playGlobal(id, 1f);
    }

    public static void playGlobal(String id, float volumeMul) {
        SoundDefinition def = SoundDefinition.get(id);
        if (def == null) return;
        PENDING.add(new PlayReq(def, 0, 0, 0, true, null, volumeMul, null));
    }

    /**
     * Sound that follows a moving thing (entity hums, held item loops).
     * The supplier is read every frame until the sound ends or is stopped.
     *
     * @return a handle for {@link #stopAttached}, or -1 if unavailable.
     */
    public static long playAttached(String id, DoubleSupplier position) {
        return playAttached(id, position, 1f);
    }

    public static long playAttached(String id, DoubleSupplier position, float volumeMul) {
        SoundDefinition def = SoundDefinition.get(id);
        if (def == null) return -1;
        long handle = NEXT_HANDLE.getAndIncrement();
        PENDING.add(new PlayReq(def, 0, 0, 0, false, position, volumeMul,
                "handle:" + handle));
        return handle;
    }

    public static void stopAttached(long handle) {
        for (Iterator<Active> it = ACTIVE.iterator(); it.hasNext(); ) {
            Active a = it.next();
            if (("handle:" + handle).equals(a.ambientKey)) {
                AL10.alSourceStop(a.source);
                it.remove();
                return;
            }
        }
    }

    private static final java.util.concurrent.atomic.AtomicLong NEXT_HANDLE =
            new java.util.concurrent.atomic.AtomicLong(1);

    /**
     * NBT-attached sounds — the mirror of ParticleEngine.ambientFromNbt.
     * Call every frame while the source (item drop, block entity, entity)
     * exists. The {@code "sounds"} tag is either a def id string or a
     * compound: {@code {id, rate, volume}}. rate &gt; 0: re-plays rate×/sec.
     * rate 0 or a loop def: one looping voice per key, auto-stopped ~1s
     * after the last tick that mentions it.
     *
     * @param key stable identity of the source (entity id, drop id...)
     */
    public static void ambientFromNbt(NbtCompound data, String key,
                                      double x, double y, double z, float dt) {
        if (data == null || !data.has("sounds")) return;
        String id = data.getString("sounds");
        float rate = 0;
        float volume = 1;
        NbtCompound spec = data.getCompound("sounds");
        if (spec != null) {
            id = spec.getString("id");
            rate = spec.getFloat("rate", 0);
            volume = spec.getFloat("volume", 1);
        }
        if (id == null) return;
        SoundDefinition def = SoundDefinition.get(id);
        if (def == null) return;

        if (rate > 0 && !def.loop) {
            // Rate-based re-play: probabilistic per-frame like particles.
            if (RAND.nextFloat() < rate * dt) play(id, x, y, z, volume);
            return;
        }
        // Looping voice keyed by this source: attach once, keep alive.
        String k = "nbt:" + key;
        Active a = AMBIENT_LOOPS.get(k);
        if (a != null) {
            a.lastSeenNanos = System.nanoTime();
            return;
        }
        PlayReq req = new PlayReq(def, x, y, z, false, null, volume, k);
        PENDING.add(req);
    }

    // ------------------------------------------------------------------
    // Per-frame update (render thread)
    // ------------------------------------------------------------------

    /**
     * Drains queued plays, updates the listener from the camera, moves
     * following voices, reaps finished ones, and stops ambient loops whose
     * sources vanished. Call once per frame from the render loop.
     */
    public static void update(Camera camera, float dt) {
        init();
        if (!enabled) {
            PENDING.clear();
            return;
        }

        PlayReq req;
        while ((req = PENDING.poll()) != null) startPlay(req);

        if (camera != null) {
            // Listener: position + orientation from the view matrix basis.
            // (lookAt rows: 0=right, 1=up, 2=-forward — convention-proof.)
            Matrix4f v = camera.getViewMatrix();
            float fx = -v.m02(), fy = -v.m12(), fz = -v.m22();
            float ux = v.m01(), uy = v.m11(), uz = v.m21();
            var pos = camera.getPosition();
            AL10.alListener3f(AL10.AL_POSITION, (float) pos.x, (float) pos.y, (float) pos.z);
            LISTENER_ORIENTATION.put(0, fx).put(1, fy).put(2, fz).put(3, ux).put(4, uy).put(5, uz);
            AL10.alListenerfv(AL10.AL_ORIENTATION, LISTENER_ORIENTATION);
        }

        float master = masterGain();
        long now = System.nanoTime();
        for (Iterator<Active> it = ACTIVE.iterator(); it.hasNext(); ) {
            Active a = it.next();
            int state = AL10.alGetSourcei(a.source, AL10.AL_SOURCE_STATE);
            boolean done = state == AL10.AL_STOPPED;
            // Ambient loop whose source stopped ticking it -> reap.
            if (!done && a.ambientKey != null && a.ambientKey.startsWith("nbt:")
                    && now - a.lastSeenNanos > 1_000_000_000L) {
                AL10.alSourceStop(a.source);
                done = true;
            }
            if (done) {
                if (a.ambientKey != null && a.follow == null)
                    AMBIENT_LOOPS.remove(a.ambientKey);
                it.remove();
                FREE.add(a.source);
                continue;
            }
            if (a.follow != null) {
                AL10.alSource3f(a.source, AL10.AL_POSITION,
                        (float) a.follow.getAsDouble(),
                        (float) a.follow.getAsDouble(),
                        (float) a.follow.getAsDouble());
            }
            AL10.alSourcef(a.source, AL10.AL_GAIN,
                    a.baseGain * master * categoryGain(a.def.category));
        }
    }

    private static final FloatBuffer LISTENER_ORIENTATION =
            ByteBuffer.allocateDirect(6 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();

    private static float masterGain() {
        // Perceptual curve: slider 50 should sound like half loudness.
        float v = Settings.get().volume / 100f;
        return v * v;
    }

    private static float categoryGain(String category) {
        Float g = CATEGORY_GAIN.get(category);
        return g != null ? g : 1f;
    }

    private static void startPlay(PlayReq req) {
        String file = req.def.files.get(RAND.nextInt(req.def.files.size()));
        int buffer = getBuffer(file);
        if (buffer < 0) return;
        int src = acquireSource();
        if (src < 0) return;

        AL10.alSourcei(src, AL10.AL_BUFFER, buffer);
        AL10.alSourcei(src, AL10.AL_SOURCE_RELATIVE, req.global ? AL10.AL_TRUE : AL10.AL_FALSE);
        if (req.global) {
            AL10.alSource3f(src, AL10.AL_POSITION, 0f, 0f, 0f);
        } else {
            AL10.alSource3f(src, AL10.AL_POSITION, (float) req.x, (float) req.y, (float) req.z);
        }
        AL10.alSource3f(src, AL10.AL_VELOCITY, 0f, 0f, 0f);
        float volJit = req.def.volumeJitter > 0
                ? 1f + (RAND.nextFloat() * 2f - 1f) * req.def.volumeJitter : 1f;
        float pitchJit = req.def.pitchJitter > 0
                ? 1f + (RAND.nextFloat() * 2f - 1f) * req.def.pitchJitter : 1f;
        Active a = new Active();
        a.source = src;
        a.def = req.def;
        a.baseGain = req.def.volume * volJit * req.volumeMul;
        a.follow = req.follow;
        a.ambientKey = req.ambientKey;
        a.lastSeenNanos = System.nanoTime();
        AL10.alSourcef(src, AL10.AL_GAIN, a.baseGain * masterGain() * categoryGain(req.def.category));
        AL10.alSourcef(src, AL10.AL_PITCH, req.def.pitch * pitchJit);
        AL10.alSourcef(src, AL10.AL_REFERENCE_DISTANCE, req.def.refDistance);
        AL10.alSourcef(src, AL10.AL_MAX_DISTANCE, req.def.maxDistance);
        AL10.alSourcei(src, AL10.AL_LOOPING,
                (req.def.loop || (req.ambientKey != null && req.follow == null && !req.global))
                        ? AL10.AL_TRUE : AL10.AL_FALSE);
        AL10.alSourcePlay(src);
        ACTIVE.add(a);
        if (req.ambientKey != null && req.follow == null && !req.global)
            AMBIENT_LOOPS.put(req.ambientKey, a);
    }

    /** A free pool voice, else steal the oldest active non-loop, else -1. */
    private static int acquireSource() {
        Integer free = FREE.poll();
        if (free != null) return free;
        for (Iterator<Active> it = ACTIVE.iterator(); it.hasNext(); ) {
            Active a = it.next();
            if (a.def.loop || a.ambientKey != null) continue; // never steal loops
            AL10.alSourceStop(a.source);
            it.remove();
            return a.source;
        }
        return -1;
    }

    // ------------------------------------------------------------------
    // FLAC decoding (Java Sound SPI -> mono 16-bit OpenAL buffer)
    // ------------------------------------------------------------------

    /** OpenAL buffer id, or -1 (decode failure logged once per file). */
    private static int getBuffer(String file) {
        init();
        if (!enabled) return -1;
        Integer cached = BUFFERS.get(file);
        if (cached != null) return cached;
        String bad = BAD.get(file);
        if (bad != null) return -1;
        try {
            int buffer = decodeFlac(file);
            BUFFERS.put(file, buffer);
            return buffer;
        } catch (Throwable t) {
            System.err.println("[audio] failed to decode sounds/flac/" + file + ".flac: " + t);
            BAD.put(file, t.toString());
            return -1;
        }
    }

    private static int decodeFlac(String file) throws Exception {
        InputStream raw = SoundEngine.class.getClassLoader()
                .getResourceAsStream("sounds/flac/" + file + ".flac");
        if (raw == null) throw new Exception("resource not found");
        AudioInputStream flac = AudioSystem.getAudioInputStream(new BufferedInputStream(raw));
        AudioFormat src = flac.getFormat();
        // Decode to PCM at native channels/rate, then downmix to mono in Java
        // (OpenAL only spatializes mono buffers).
        AudioFormat target = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED,
                src.getSampleRate(), 16, src.getChannels(), 2 * src.getChannels(),
                src.getSampleRate(), false);
        AudioInputStream pcm = AudioSystem.getAudioInputStream(target, flac);
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 16);
        byte[] buf = new byte[8192];
        int n;
        while ((n = pcm.read(buf)) > 0) out.write(buf, 0, n);
        pcm.close();

        byte[] all = out.toByteArray();
        int channels = src.getChannels();
        int frames = all.length / (2 * channels);
        ByteBuffer mono = ByteBuffer.allocateDirect(frames * 2).order(ByteOrder.nativeOrder());
        for (int i = 0; i < frames; i++) {
            int acc = 0;
            for (int c = 0; c < channels; c++) {
                int lo = all[(i * channels + c) * 2] & 0xFF;
                int hi = all[(i * channels + c) * 2 + 1];
                acc += (short) ((hi << 8) | lo);
            }
            acc /= channels;
            mono.putShort((short) acc);
        }
        mono.flip();
        int buffer = AL10.alGenBuffers();
        AL10.alBufferData(buffer, AL10.AL_FORMAT_MONO16, mono, (int) src.getSampleRate());
        int err = AL10.alGetError();
        if (err != AL10.AL_NO_ERROR) {
            AL10.alDeleteBuffers(buffer);
            throw new Exception("alBufferData error 0x" + Integer.toHexString(err));
        }
        return buffer;
    }
}
