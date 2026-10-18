package net.openvoxel.engine.rendering;

import org.lwjgl.opengl.GL30;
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
		int totalHeight = this.height;
		int framePixels = this.width;
		if (totalHeight <= 0 || framePixels <= 0)
			return 0f;
		float frameHeightFraction = (float) framePixels / (float) totalHeight;
		float texel = 1.0f / (float) totalHeight;
		float pad = 0.5f * texel;
		return currentFrame * frameHeightFraction + pad;
	}

	public float getFrameScale() {
		int totalHeight = this.height;
		int framePixels = this.width;
		if (totalHeight <= 0 || framePixels <= 0)
			return 1f;
		float frameHeightFraction = (float) framePixels / (float) totalHeight;
		float texel = 1.0f / (float) totalHeight;
		float pad = 0.5f * texel;
		return frameHeightFraction - 2.0f * pad;
	}

	@Override
	public void bind() {
		GL30.glActiveTexture(GL30.GL_TEXTURE0);
		super.bind(); // lazy-uploads on first use (render thread)
		// cached uniform locations -- glGet* queries here forced a driver
		// sync per batch per frame.
	}

}
