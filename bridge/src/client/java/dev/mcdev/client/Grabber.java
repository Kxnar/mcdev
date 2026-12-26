package dev.mcdev.client;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.LongUnaryOperator;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import dev.mcdev.Call;
import dev.mcdev.Failure;
import org.lwjgl.system.MemoryUtil;

/**
 * Copies frames from the game's framebuffer at one stage of drawing. The render thread takes them and
 * the request thread collects them, so a slow reader costs dropped frames and not a slow game.
 */
final class Grabber implements AutoCloseable {
	/** What to copy: the whole frame, the world before the interface is drawn, or the interface alone. */
	enum Stage { FINAL, WORLD, UI }

	/** An image as four bytes a pixel, red first, top row first. */
	record Frame(long index, long number, long timeNanos, int width, int height, byte[] pixels) {
	}

	private static final List<Grabber> ACTIVE = new ArrayList<>();

	private final Stage stage;
	private final int[] crop;
	/** Given the time, says which frame of the result this one is, or -1 to pass. Render thread only. */
	private final LongUnaryOperator wanted;
	private final int backlog;
	/** Only a frame begun after the request may answer it. */
	private final long after;
	private final LinkedBlockingQueue<Frame> ready = new LinkedBlockingQueue<>();
	private final List<Long> dropped = new ArrayList<>();
	/** One for every frame copied. The pixels arrive a few frames later. */
	private final Semaphore copied = new Semaphore(0);
	private int waiting;
	private boolean closed;
	private volatile RuntimeException failure;

	// Render thread only.
	private long index = -1;
	private boolean secondPass, hidden;
	private byte[] overBlack;

	private Grabber(Stage stage, int[] crop, int backlog, long after, LongUnaryOperator wanted) {
		this.stage = stage;
		this.crop = crop;
		this.backlog = backlog;
		this.after = after;
		this.wanted = wanted;
	}

	static Grabber open(Stage stage, int[] crop, int backlog, long after, LongUnaryOperator wanted) {
		Grabber grabber = new Grabber(stage, crop, backlog, after, wanted);
		synchronized (ACTIVE) {
			for (Grabber other : ACTIVE) {
				if (stage == Stage.UI || other.stage == Stage.UI) throw new Failure("busy", "the interface alone cannot be captured while another capture runs");
			}
			ACTIVE.add(grabber);
		}
		return grabber;
	}

	private static List<Grabber> active() {
		synchronized (ACTIVE) {
			return ACTIVE.isEmpty() ? List.of() : List.copyOf(ACTIVE);
		}
	}

	static boolean any() {
		synchronized (ACTIVE) {
			return !ACTIVE.isEmpty();
		}
	}

	// Hooks on the render thread.

	/** The world is drawn and the interface is not. */
	static void beforeInterface() {
		for (Grabber grabber : active()) grabber.begin();
	}

	private static boolean hiding, hiddenBefore;

	/** The hand and the block outline are part of the world's picture but belong to the HUD, unless someone else wants that too. */
	static void beginFrame() {
		List<Grabber> active = active();
		boolean hide = !active.isEmpty() && active.stream().allMatch(grabber -> grabber.stage == Stage.WORLD);
		for (Grabber grabber : active) grabber.hidden = hide;
		if (!hide || hiding) return;
		hiding = true;
		hiddenBefore = ClientMc.hideHud(true);
	}

	/** The frame is complete. */
	static void completed() {
		if (hiding) ClientMc.hideHud(hiddenBefore);
		hiding = false;
		for (Grabber grabber : active()) grabber.end();
	}

	private void begin() {
		if (Frames.count() <= this.after || this.failure != null) return;
		// Opened after this frame was prepared. One beside a full picture has to take the hand with it.
		if (this.stage == Stage.WORLD && !this.hidden && active().stream().allMatch(grabber -> grabber.stage == Stage.WORLD)) return;
		if (!this.secondPass) {
			this.index = this.wanted.applyAsLong(System.nanoTime());
			if (this.index < 0) return;
			synchronized (this) {
				if (this.waiting >= this.backlog) {
					this.dropped.add(this.index);
					this.index = -1;
					return;
				}
				this.waiting++;
			}
		}
		if (this.stage == Stage.WORLD) this.copy(null);
		// Drawing the interface once over black and once over white shows how much of each pixel it covers.
		if (this.stage == Stage.UI) ClientMc.fill(ClientMc.mainTarget(), this.secondPass);
	}

	private void end() {
		if (this.index < 0) return;
		if (this.stage == Stage.UI && !this.secondPass) {
			this.secondPass = true;
			this.read(pixels -> this.overBlack = pixels);
			return;
		}
		if (this.stage == Stage.UI) this.copy(this);
		else if (this.stage == Stage.FINAL) this.copy(null);
		this.secondPass = false;
		this.index = -1;
	}

	private void copy(Grabber pair) {
		long index = this.index, number = Frames.count(), time = System.nanoTime();
		int width = this.width(), height = this.height();
		this.read(pixels -> {
			byte[] whole = pair == null ? pixels : separate(pair.overBlack, pixels);
			synchronized (this) {
				if (!this.closed) this.ready.add(new Frame(index, number, time, width, height, whole));
			}
		});
		this.copied.release();
	}

	private int width() {
		return this.crop == null ? ClientMc.mainTarget().width : this.crop[2];
	}

	private int height() {
		return this.crop == null ? ClientMc.mainTarget().height : this.crop[3];
	}

	private void read(java.util.function.Consumer<byte[]> done) {
		RenderTarget target = ClientMc.mainTarget();
		int[] part = this.crop == null ? new int[] {0, 0, target.width, target.height} : this.crop;
		if (part[0] + part[2] > target.width || part[1] + part[3] > target.height) {
			this.failure = Failure.badRequest("crop is outside the " + target.width + "x" + target.height + " framebuffer");
			this.copied.release();
			return;
		}
		ClientMc.capture(target, image -> {
			try (image) {
				done.accept(pixels(image, part));
			}
		});
	}

	private static byte[] pixels(NativeImage image, int[] part) {
		byte[] out = new byte[part[2] * part[3] * 4];
		for (int row = 0; row < part[3]; row++) {
			MemoryUtil.memByteBuffer(image.pixels + ((long) (part[1] + row) * image.getWidth() + part[0]) * 4, part[2] * 4).get(out, row * part[2] * 4, part[2] * 4);
		}
		return out;
	}

	/** A pixel the interface covers by a share a is c * a over black and c * a + 1 - a over white. */
	private static byte[] separate(byte[] black, byte[] white) {
		if (black.length != white.length) return white;
		byte[] out = new byte[black.length];
		for (int i = 0; i < out.length; i += 4) {
			int least = 255;
			for (int c = 0; c < 3; c++) least = Math.min(least, (white[i + c] & 255) - (black[i + c] & 255));
			// The crosshair inverts what is behind it, so white can end up darker than black.
			int alpha = Math.min(255, 255 - least);
			if (alpha <= 0) continue;
			for (int c = 0; c < 3; c++) out[i + c] = (byte) Math.min(255, (black[i + c] & 255) * 255 / alpha);
			out[i + 3] = (byte) alpha;
		}
		return out;
	}

	// The request thread.

	/** The next frame, or null if none came in time. */
	Frame poll(long millis) throws InterruptedException {
		Frame frame = this.ready.poll(millis, TimeUnit.MILLISECONDS);
		if (frame != null) {
			synchronized (this) {
				this.waiting--;
			}
		}
		if (this.failure != null) throw this.failure;
		return frame;
	}

	/** Waits until another frame is copied, without waiting for its pixels. */
	void awaitCopy(Call call) {
		try {
			if (!this.copied.tryAcquire(Math.max(0, call.remainingNanos()), TimeUnit.NANOSECONDS)) throw new Failure("timeout", "no frame was drawn");
		} catch (InterruptedException e) {
			throw new Failure("cancelled", "the caller disconnected");
		}
		if (this.failure != null) throw this.failure;
	}

	/** Whether no pixels have arrived that were not collected. */
	boolean empty() {
		return this.ready.isEmpty();
	}

	/** Whether nothing taken so far is still on its way. */
	synchronized boolean drained() {
		return this.waiting == 0;
	}

	synchronized List<Long> dropped() {
		return List.copyOf(this.dropped);
	}

	@Override
	public void close() {
		synchronized (ACTIVE) {
			ACTIVE.remove(this);
		}
		synchronized (this) {
			this.closed = true;
			this.ready.clear();
		}
	}
}
