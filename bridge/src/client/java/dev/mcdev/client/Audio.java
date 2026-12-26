package dev.mcdev.client;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

import dev.mcdev.Bridge;
import dev.mcdev.GameClock;
import dev.mcdev.GameThread;
import dev.mcdev.Reply;
import org.lwjgl.BufferUtils;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.SOFTLoopback;

/**
 * The sound of a hidden game. OpenAL mixes it into memory instead of a loudspeaker, by the game's clock, so it stays
 * with the picture in fixed-step recordings too. Mixing goes on while nobody records, because sounds only end that way.
 */
public final class Audio {
	static final int RATE = 48_000;
	/** Two channels of 16 bits. */
	private static final int FRAME = 4;
	private static final int CHUNK = RATE / 20;
	/** After a longer gap than this the time is left out. */
	private static final int GAP = RATE * 5;

	private static final List<Tap> TAPS = new ArrayList<>();
	private static final ByteBuffer BUFFER = BufferUtils.createByteBuffer(CHUNK * FRAME);
	private static Thread pump;
	/** 0 without a device to mix for. */
	private static long device;
	private static long origin, mixed;

	private Audio() {
	}

	/** Called where the game opens a device. 0 leaves that to the game. */
	public static synchronized long open() {
		if (!ClientBridge.HIDDEN) return 0;
		try {
			if (!ALC10.alcIsExtensionPresent(0, "ALC_SOFT_loopback")) return 0;
			long opened = SOFTLoopback.alcLoopbackOpenDeviceSOFT((ByteBuffer) null);
			if (opened != 0 && !SOFTLoopback.alcIsRenderFormatSupportedSOFT(opened, RATE, SOFTLoopback.ALC_STEREO_SOFT, SOFTLoopback.ALC_SHORT_SOFT)) {
				ALC10.alcCloseDevice(opened);
				return 0;
			}
			device = 0;
			candidate = opened;
			return opened;
		} catch (RuntimeException | LinkageError e) {
			Bridge.LOGGER.warn("Sound cannot be recorded", e);
			return 0;
		}
	}

	/** Opened, but without a context yet that says what to mix. */
	private static long candidate;

	public static synchronized boolean owns(long handle) {
		return handle != 0 && (handle == candidate || handle == device);
	}

	/** What the game asked of its context, and the format that a device in memory needs besides. */
	public static IntBuffer attributes(IntBuffer wanted) {
		IntBuffer out = BufferUtils.createIntBuffer((wanted == null ? 0 : wanted.remaining()) + 7);
		for (int i = wanted == null ? 0 : wanted.position(); wanted != null && i + 1 < wanted.limit() && wanted.get(i) != 0; i += 2) out.put(wanted.get(i)).put(wanted.get(i + 1));
		out.put(SOFTLoopback.ALC_FORMAT_CHANNELS_SOFT).put(SOFTLoopback.ALC_STEREO_SOFT);
		out.put(SOFTLoopback.ALC_FORMAT_TYPE_SOFT).put(SOFTLoopback.ALC_SHORT_SOFT);
		out.put(ALC10.ALC_FREQUENCY).put(RATE);
		return out.put(0).flip();
	}

	public static synchronized void begin(long handle) {
		candidate = 0;
		device = handle;
		origin = GameClock.nanos();
		mixed = 0;
		if (pump == null) pump = GameThread.start("mcdev sound", Audio::pump);
	}

	/** The game is about to close it. */
	public static synchronized void end(long handle) {
		if (handle == device) device = 0;
		if (handle == candidate) candidate = 0;
	}

	private static void pump() {
		while (true) {
			try {
				mix();
			} catch (RuntimeException | LinkageError e) {
				Bridge.LOGGER.error("Sound can no longer be recorded", e);
				synchronized (Audio.class) {
					device = 0;
				}
			}
			LockSupport.parkNanos(10_000_000);
		}
	}

	private static synchronized void mix() {
		if (device == 0) return;
		long now = GameClock.nanos();
		long due = (now - origin) * RATE / 1_000_000_000 - mixed;
		if (due > GAP || due < 0) {
			origin = now;
			mixed = 0;
			return;
		}
		while (due > 0) {
			int frames = (int) Math.min(due, CHUNK);
			SOFTLoopback.alcRenderSamplesSOFT(device, BUFFER.clear(), frames);
			if (!TAPS.isEmpty()) {
				byte[] pcm = new byte[frames * FRAME];
				BUFFER.get(0, pcm);
				for (Tap tap : TAPS) tap.chunks.add(new Chunk(origin + mixed * 1_000_000_000 / RATE, pcm));
			}
			mixed += frames;
			due -= frames;
		}
	}

	/** The game's time that everything is mixed up to. */
	private static synchronized long until() {
		return device == 0 ? Long.MAX_VALUE : origin + mixed * 1_000_000_000 / RATE;
	}

	private record Chunk(long time, byte[] pcm) {
	}

	/** Null if the game's sound goes to a loudspeaker or nowhere. */
	static synchronized Tap tap() {
		if (device == 0) return null;
		Tap tap = new Tap();
		TAPS.add(tap);
		return tap;
	}

	/** What is heard from some moment on. */
	static final class Tap implements AutoCloseable {
		private final ArrayDeque<Chunk> chunks = new ArrayDeque<>();
		/** Samples sent since the start. */
		private long sent;

		/** Sends what there is since the start, with silence for time that was left out. */
		void send(Reply reply, long start) throws IOException {
			while (true) {
				Chunk chunk;
				synchronized (Audio.class) {
					chunk = this.chunks.poll();
				}
				if (chunk == null) return;
				long at = Math.floorDiv((chunk.time - start) * RATE, 1_000_000_000L);
				int length = chunk.pcm.length / FRAME;
				// Rounding is no gap.
				if (Math.abs(at - this.sent) < RATE / 1000) at = this.sent;
				if (at + length <= this.sent) continue;
				int cut = (int) Math.max(0, this.sent - at);
				for (long silence = at - this.sent; silence > 0; silence -= CHUNK) reply.sound(new byte[(int) Math.min(silence, CHUNK) * FRAME]);
				reply.sound(cut == 0 ? chunk.pcm : java.util.Arrays.copyOfRange(chunk.pcm, cut * FRAME, chunk.pcm.length));
				this.sent = at + length;
			}
		}

		/** Sends the rest up to a moment that has come already. */
		void finish(Reply reply, long start, long end) throws IOException {
			long patience = System.nanoTime() + 1_000_000_000L;
			// Mixing stops at the last whole sample, which is up to one short of a clock that is held.
			while (until() + 1_000_000_000L / RATE + 1 < end && System.nanoTime() < patience) LockSupport.parkNanos(5_000_000);
			this.send(reply, start);
		}

		@Override
		public void close() {
			synchronized (Audio.class) {
				TAPS.remove(this);
			}
		}
	}
}
