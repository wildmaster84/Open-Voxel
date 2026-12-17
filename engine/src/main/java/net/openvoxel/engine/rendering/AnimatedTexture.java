package net.openvoxel.engine.rendering;

import org.lwjgl.stb.STBImage;
import java.nio.ByteBuffer;

public class AnimatedTexture extends Texture {
	private final int frames;
	private final float frameDuration;
	private final boolean pingPong;
	private float timer = 0f;
	private int currentFrame = 0;
	private int step = 0;

	private long arrayHandle;
	private boolean arrayRegistered;

	public AnimatedTexture(String filepath, float frameDurationSeconds) {
		this(filepath, frameDurationSeconds, null);
	}

	public AnimatedTexture(String filepath, float frameDurationSeconds, Boolean pingPongOverride) {
		super(filepath);
		int detectedFrames = Math.max(1, height / Math.max(1, width));
		this.frames = detectedFrames;
		this.frameDuration = Math.max(0.01f, frameDurationSeconds);
		this.pingPong = (pingPongOverride != null)
				? pingPongOverride
				: detectPingPong(frames);
	}

	public void update(float deltaSeconds) {
		if (frames <= 1)
			return;
		timer += deltaSeconds;
		while (timer >= frameDuration) {
			timer -= frameDuration;
			if (pingPong) {
				step = (step + 1) % (2 * frames - 2);
				currentFrame = step < frames ? step : (2 * frames - 2) - step;
			} else {
				currentFrame = (currentFrame + 1) % frames;
			}
		}
	}

	private boolean detectPingPong(int frames) {
		if (frames < 3 || pendingPixels == null) return false;
		int frameBytes = width * width * 4;
		long consecSum = 0;
		for (int f = 0; f < frames - 1; f++)
			consecSum += frameDiff(pendingPixels, pendingPixelOffset + f * frameBytes,
					pendingPixelOffset + (f + 1) * frameBytes, frameBytes);
		double avgConsec = (double) consecSum / (frames - 1);
		long wrap = frameDiff(pendingPixels, pendingPixelOffset + (frames - 1) * frameBytes,
				pendingPixelOffset, frameBytes);
		return wrap > avgConsec * 2.5;
	}

	private static long frameDiff(ByteBuffer img, int offA, int offB, int frameBytes) {
		long sum = 0;
		for (int i = 0; i < frameBytes; i += 8)
			sum += Math.abs((img.get(offA + i) & 0xFF) - (img.get(offB + i) & 0xFF));
		return sum;
	}

	public float getFrameOffset() {
		return currentFrame;
	}

	public float getFrameScale() {
		return 1f;
	}

	public int frameCount() { return frames; }

	@Override
	public void initArrayLayers(int layerCount) {
		if (arrayRegistered) return;
		arrayRegistered = true;
		arrayLayerDirty = true;
		BlockTextureArray.registerAnimated(this);
	}

	@Override
	public boolean hasArrayLayer() { return arrayRegistered; }

	@Override
	public int arrayLayerIndex() { return arrayRegistered ? 0 : -1; }

	public void bindArray() {
		long h = arrayHandle != 0 ? arrayHandle : BlockTextureArray.handle();
		net.openvoxel.engine.gfx.Gfx.get().bindTextureArray(h, 0);
	}

	@Override
	void uploadArrayLayers() {
		if (!arrayRegistered || !arrayLayerDirty) return;
		if (pendingPixels == null) redecodeForArray();
		if (pendingPixels == null) return;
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
		STBImage.stbi_image_free(pendingPixels);
		pendingPixels = null;
		pendingPixelOffset = 0;
	}

	@Override
	public void bind() {
		if (id == 0 && pendingPixels == null) {
			try { redecodeForArray(); } catch (Throwable ignored) {}
		}
		super.bind();
	}

}
