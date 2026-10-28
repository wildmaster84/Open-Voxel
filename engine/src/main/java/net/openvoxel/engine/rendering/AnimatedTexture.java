package net.openvoxel.engine.rendering;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.stb.STBImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Path;

public class AnimatedTexture extends Texture {
	private final int frames;
	private final float frameDuration;
	private final boolean pingPong;
	private float timer = 0f;
	private int currentFrame = 0;
	private int step = 0;

	// ---- own texture array (native frame size — NOT the shared 16x16
	// block array: liquid strips are 512px+ per frame). One layer per
	// animation frame; created lazily on the render thread. ----
	private long arrayHandle;
	private boolean arrayRegistered;

	public AnimatedTexture(String filepath, float frameDurationSeconds) {
		this(filepath, frameDurationSeconds, null);
	}

	/** @param pingPongOverride TRUE = play 0..N-1..1 ping-pong (MC lava
	 *  strips), FALSE = linear loop, null = auto-detect from pixels. */
	public AnimatedTexture(String filepath, float frameDurationSeconds, Boolean pingPongOverride) {
		super(filepath);
		int detectedFrames = Math.max(1, height / Math.max(1, width));
		this.frames = detectedFrames;
		this.frameDuration = Math.max(0.01f, frameDurationSeconds);
		this.pingPong = (pingPongOverride != null)
				? pingPongOverride
				: detectPingPong(filepath, frames);
	}

	public void update(float deltaSeconds) {
		if (frames <= 1)
			return;
		timer += deltaSeconds;
		while (timer >= frameDuration) {
			timer -= frameDuration;
			if (pingPong) {
				// 0,1,...,N-1,N-2,...,1,0,1,... -- endpoints play once per
				// cycle, matching MC's lava_still frame list.
				step = (step + 1) % (2 * frames - 2);
				currentFrame = step < frames ? step : (2 * frames - 2) - step;
			} else {
				currentFrame = (currentFrame + 1) % frames;
			}
		}
	}

	/** Auto-detect ping-pong strips without any sidecar metadata: in a
	 *  wrap-around strip (water) the last frame flows smoothly into the
	 *  first, so last->first pixel diff ~= consecutive-frame diff. In a
	 *  ping-pong strip (lava) frames 0 and N-1 are opposite ends of the
	 *  cycle, so the wrap diff dwarfs the typical step. */
	private static boolean detectPingPong(String filepath, int frames) {
		if (frames < 3) return false;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			IntBuffer w = stack.mallocInt(1);
			IntBuffer h = stack.mallocInt(1);
			IntBuffer c = stack.mallocInt(1);
			// Disk first, then classpath (jar) -- same fallback chain as Texture.decode.
			ByteBuffer img = STBImage.stbi_load(Path.of("./", filepath).toString(), w, h, c, 4);
			if (img == null) img = loadFromResource(filepath, w, h, c);
			if (img == null) return false;
			try {
				int width = w.get(0);
				int frameBytes = width * width * 4;
				long consecSum = 0;
				for (int f = 0; f < frames - 1; f++)
					consecSum += frameDiff(img, f * frameBytes, (f + 1) * frameBytes, frameBytes);
				double avgConsec = (double) consecSum / (frames - 1);
				long wrap = frameDiff(img, (frames - 1) * frameBytes, 0, frameBytes);
				return wrap > avgConsec * 2.5;
			} finally {
				STBImage.stbi_image_free(img);
			}
		} catch (IOException | RuntimeException t) {
			return false; // headless / unreadable: linear default
		}
	}

	/** Classpath (jar) fallback mirroring Texture.decode: reads the resource
	 *  and decodes via stbi_load_from_memory so animation strips bundled in
	 *  the jar still get ping-pong detection. */
	private static ByteBuffer loadFromResource(String filepath, IntBuffer w, IntBuffer h, IntBuffer c) throws IOException {
		try (InputStream in = AnimatedTexture.class.getClassLoader().getResourceAsStream(filepath)) {
			if (in == null) return null;
			byte[] bytes = in.readAllBytes();
			ByteBuffer src = MemoryUtil.memAlloc(bytes.length).put(bytes).flip();
			ByteBuffer img = STBImage.stbi_load_from_memory(src, w, h, c, 4);
			MemoryUtil.memFree(src);
			return img;
		}
	}

	/** Sum of absolute byte differences between two frames (sampled). */
	private static long frameDiff(ByteBuffer img, int offA, int offB, int frameBytes) {
		long sum = 0;
		for (int i = 0; i < frameBytes; i += 8)
			sum += Math.abs((img.get(offA + i) & 0xFF) - (img.get(offB + i) & 0xFF));
		return sum;
	}

	public float getFrameOffset() {
		// Layer mode: the offset IS the frame index — the chunk shader adds
		// it to the per-vertex base layer. (The old V-scroll math is gone:
		// each frame is its own 16x16 layer, so no strip fractions, no
		// half-texel padding.)
		return currentFrame;
	}

	public float getFrameScale() {
		return 1f; // unused in layer mode; kept for API compatibility
	}

	/** Number of animation frames (= layers this texture occupies). */
	public int frameCount() { return frames; }

	@Override
	public void initArrayLayers(int layerCount) {
		// Animated strips can't share the 16x16 block array — each gets its
		// own GL_TEXTURE_2D_ARRAY sized to its frames (see uploadArrayLayers).
		if (arrayRegistered) return;
		arrayRegistered = true;
		arrayLayerDirty = true; // ensureReady() creates + uploads on first frame
		BlockTextureArray.registerAnimated(this);
	}

	@Override
	public boolean hasArrayLayer() { return arrayRegistered; }

	/** Own array: faces always start at layer 0; the frame is the uniform. */
	@Override
	public int arrayLayerIndex() { return arrayRegistered ? 0 : -1; }

	/** Binds this texture's private array for the chunk shader (unit 0). */
	public void bindArray() {
		// Not yet uploaded (first frame race / failed creation): bind the
		// shared array rather than handle 0 — sampling an incomplete texture
		// can push drivers onto a slow per-draw path.
		long h = arrayHandle != 0 ? arrayHandle : BlockTextureArray.handle();
		net.openvoxel.engine.gfx.Gfx.get().bindTextureArray(h, 0);
	}

	@Override
	void uploadArrayLayers() {
		if (!arrayRegistered || !arrayLayerDirty) return;
		if (pendingPixels == null) redecodeForArray(); // consumed by a 2D bind
		if (pendingPixels == null) return;
		// Frame stride is WIDTH rows — this is exactly the region the old
		// V-scroll sampled per frame (f*frac .. (f+1)*frac of the strip).
		// For square strips height/frames == width; for odd-width strips
		// (water_flow 1021px) it differs — width is the correct one.
		int frameH = frames > 1 ? width : height;
		long t0 = System.nanoTime();
		if (arrayHandle == 0) {
			arrayHandle = net.openvoxel.engine.gfx.Gfx.get()
					.createTextureArray(frames, width, frameH);
		}
		int frameBytes = width * frameH * 4;
		for (int f = 0; f < frames; f++) {
			java.nio.ByteBuffer view = pendingPixels.duplicate();
			view.position(pendingPixelOffset + f * frameBytes);
			view.limit(view.position() + frameBytes);
			net.openvoxel.engine.gfx.Gfx.get().uploadTextureArrayLayer(
					arrayHandle, f, view, width, frameH);
		}
		arrayLayerDirty = false;
		RenderStats.log("ARRAY-UPLOADED " + filepath + " layers=" + frames
				+ " " + width + "x" + frameH + " tookMs="
				+ String.format("%.1f", (System.nanoTime() - t0) / 1e6));
		// Strip pixels are tens of MB (512x16384 etc.) — the array now owns
		// the content, so free the decoded buffer. A later 2D bind()
		// re-decodes on demand (see below).
		STBImage.stbi_image_free(pendingPixels);
		pendingPixels = null;
		pendingPixelOffset = 0;
	}

	@Override
	public void bind() {
		// uploadArrayLayers frees the decoded strip; a 2D consumer (items,
		// UI) re-decodes on demand. Runs at most once per texture.
		if (id == 0 && pendingPixels == null) {
			try { redecodeForArray(); } catch (Throwable ignored) {}
		}
		super.bind();
	}

}
