package dev.mcdev.client;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.channels.Channels;
import java.util.concurrent.atomic.AtomicBoolean;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import dev.mcdev.Args;
import dev.mcdev.Bridge;
import dev.mcdev.Call;
import dev.mcdev.Failure;
import dev.mcdev.GameClock;
import dev.mcdev.GameThread;
import dev.mcdev.Randomness;
import dev.mcdev.Reply;
import dev.mcdev.Timings;
import dev.mcdev.World;
import net.minecraft.client.Minecraft;
import org.lwjgl.system.MemoryUtil;

/** Completed frames, read back from the game's own framebuffer. */
public final class Frames {
	/** Frames captured but not yet sent. More than this are dropped so a slow reader cannot exhaust memory. */
	private static final int BACKLOG = 32;
	/** The same for recordings, whose frames are not compressed. */
	private static final int RAW_BACKLOG = 8;
	private static final int STEPPED_BACKLOG = 6;

	private enum Action { SHOT, CAPTURE, ORBIT, POSE, CAMERA_RESET, HITBOXES, CHUNK_BORDERS, HIGHLIGHT, CLEAR_HIGHLIGHTS, RECORD, RECORD_STOP }

	private static volatile long count;

	private Frames() {
	}

	/** Called on the render thread when a frame has been drawn. */
	static void completed() {
		count++;
		long now = System.nanoTime();
		if (lastFrame != 0) INTERVALS.add(now - lastFrame);
		lastFrame = now;
		WORK.add(Minecraft.getInstance().getFrameTimeNs());
		RenderOnDemand.drawn();
		Grabber.completed();
	}

	/** Called on the render thread when a frame was left out. The time until the next one says nothing. */
	static void skipped() {
		lastFrame = 0;
	}

	/** Called on the render thread around everything the game draws. */
	public static void drawing(boolean begins) {
		if (begins) Randomness.drawing(true);
		GpuTimer.mark(begins, GPU);
	}

	/** Called on the render thread before anything of a frame is prepared. */
	public static void begin() {
		if (Bridge.ACTIVE) Grabber.beginFrame();
	}

	/** Called on the render thread when the world is drawn and the interface is not. */
	public static void beforeInterface() {
		if (Bridge.ACTIVE) Grabber.beforeInterface();
	}

	static long count() {
		return count;
	}

	/** Waits until a frame that started after this call has been drawn. */
	static void next(Call call) {
		long before = ClientBridge.TICK.run(call, Frames::count);
		ClientBridge.FRAME.await(call, () -> "no frame was drawn", () -> count > before ? Boolean.TRUE : null);
	}

	static JsonElement handle(Call call, Reply reply) throws Exception {
		Args args = call.args;
		Action action = args.choice("action", Action.class, Action.SHOT);
		switch (action) {
			case SHOT -> args.only("crop", "stage");
			case CAPTURE -> args.only("crop", "stage", "frames", "fixed", "fps", "seed");
			case RECORD -> args.only("crop", "stage", "seconds", "fixed", "fps", "seed", "sound");
			case RECORD_STOP -> args.only();
			case ORBIT -> args.only("pos", "distance", "yaw", "pitch", "speed", "seconds");
			case POSE -> args.only("at", "yaw", "pitch", "seconds", "over");
			case CAMERA_RESET, CLEAR_HIGHLIGHTS -> args.only();
			case HITBOXES, CHUNK_BORDERS -> args.only("on", "seconds");
			case HIGHLIGHT -> args.only("pos", "uuid", "seconds");
		}
		return switch (action) {
			case SHOT, CAPTURE, RECORD -> {
				try (RenderOnDemand.Hold hold = RenderOnDemand.hold(call)) {
					yield action == Action.SHOT ? shot(call, reply) : action == Action.CAPTURE ? capture(call, reply) : record(call, reply);
				}
			}
			case RECORD_STOP -> stopRecording();
			case ORBIT -> View.orbit(call);
			case POSE -> View.pose(call);
			case CAMERA_RESET -> View.resetCamera(call);
			case HITBOXES -> View.overlay(call, true);
			case CHUNK_BORDERS -> View.overlay(call, false);
			case HIGHLIGHT -> View.highlight(call);
			case CLEAR_HIGHLIGHTS -> View.clearHighlights(call);
		};
	}

	private static int[] crop(Args args) {
		if (!args.has("crop")) return null;
		double[] values = args.numbers("crop", 4, 0, 1 << 16);
		int[] out = new int[4];
		for (int i = 0; i < 4; i++) {
			if (values[i] != Math.rint(values[i])) throw Failure.badRequest("crop must be whole pixels");
			out[i] = (int) values[i];
		}
		if (out[2] == 0 || out[3] == 0) throw Failure.badRequest("crop is empty");
		return out;
	}

	private static byte[] encode(Grabber.Frame frame) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (NativeImage image = new NativeImage(frame.width(), frame.height(), false)) {
			MemoryUtil.memByteBuffer(image.pixels, frame.pixels().length).put(frame.pixels());
			if (!image.writeToChannel(Channels.newChannel(out))) throw new Failure("unavailable", "the frame could not be encoded");
		}
		return out.toByteArray();
	}

	private static JsonObject about(Grabber.Frame frame) {
		JsonObject out = new JsonObject();
		out.addProperty("frame", frame.number());
		out.addProperty("width", frame.width());
		out.addProperty("height", frame.height());
		return out;
	}

	/** What stood between the player and the world while frames were taken, which a caller that only reads the reply would miss. */
	private static final class Obstacles {
		private JsonObject screen;
		private int paused, frames;

		/** Called on the render thread for each frame taken. */
		synchronized void look() {
			this.frames++;
			if (this.screen == null && ClientMc.screen() != null) this.screen = Screens.describe(ClientMc.screen());
			if (Minecraft.getInstance().isPaused()) this.paused++;
		}

		synchronized void tell(JsonObject out) {
			if (this.screen != null) out.add("screen", this.screen);
			if (View.camera() != null) out.addProperty("camera", View.camera());
			if (this.paused == 0) return;
			if (this.frames > 1) out.addProperty("paused_frames", this.paused);
			out.addProperty("warning", (this.frames > 1 ? "the game was paused in " + this.paused + " of " + this.frames + " frames" : "the game is paused") + ", so nothing moves. Use close first");
		}
	}

	private static Grabber.Stage stage(Args args) {
		return args.choice("stage", Grabber.Stage.class, Grabber.Stage.FINAL);
	}

	/** Waits for the next frame. */
	private static Grabber.Frame take(Call call, Grabber grabber) {
		try {
			while (true) {
				Grabber.Frame frame = grabber.poll(20);
				if (frame != null) return frame;
				if (call.remainingNanos() <= 0) throw new Failure("timeout", "no frame was drawn");
			}
		} catch (InterruptedException e) {
			throw new Failure("cancelled", "the caller disconnected");
		}
	}

	private static JsonElement shot(Call call, Reply reply) throws IOException {
		int[] crop = crop(call.args);
		Grabber.Stage stage = stage(call.args);
		long before = ClientBridge.TICK.run(call, Frames::count);
		boolean[] taken = {false};
		Obstacles obstacles = new Obstacles();
		try (Grabber grabber = Grabber.open(stage, crop, 1, before, time -> {
			if (taken[0]) return -1;
			taken[0] = true;
			obstacles.look();
			return 0;
		})) {
			Grabber.Frame frame = take(call, grabber);
			JsonObject about = about(frame);
			obstacles.tell(about);
			reply.image(about, encode(frame));
			return about;
		}
	}

	private static JsonElement capture(Call call, Reply reply) throws IOException {
		int wanted = call.args.integer("frames", 1, 600, 60);
		if (call.args.has("seed") && !call.args.flag("fixed", false)) throw Failure.badRequest("seed needs fixed, or run it on its own");
		if (call.args.flag("fixed", false)) return stepped(call, reply, wanted, 0, false);
		int[] crop = crop(call.args);
		Grabber.Stage stage = stage(call.args);
		long before = ClientBridge.TICK.run(call, Frames::count);
		long started = System.nanoTime();
		long[] next = {0};
		Obstacles obstacles = new Obstacles();
		int sent = 0;
		try (Grabber grabber = Grabber.open(stage, crop, BACKLOG, before, time -> {
			if (next[0] >= wanted) return -1;
			obstacles.look();
			return next[0]++;
		})) {
			while (sent + grabber.dropped().size() < wanted) {
				Grabber.Frame frame;
				try {
					frame = grabber.poll(20);
				} catch (InterruptedException e) {
					throw new Failure("cancelled", "the caller disconnected");
				}
				if (frame == null) {
					if (call.remainingNanos() <= 0) throw new Failure("timeout", "only " + sent + " of " + wanted + " frames were drawn");
					continue;
				}
				JsonObject about = about(frame);
				about.addProperty("time_ms", (frame.timeNanos() - started) / 1e6);
				reply.image(about, encode(frame));
				sent++;
			}
			JsonObject out = new JsonObject();
			out.addProperty("frames", sent);
			JsonArray dropped = new JsonArray();
			grabber.dropped().forEach(dropped::add);
			out.add("dropped", dropped);
			obstacles.tell(out);
			return out;
		}
	}

	// Recording.

	/** Asks the running recording to end. Null when there is none. */
	private static volatile AtomicBoolean recording;

	private static JsonElement record(Call call, Reply reply) throws IOException {
		if (call.args.has("seed") && !call.args.flag("fixed", false)) throw Failure.badRequest("seed needs fixed, or run it on its own");
		AtomicBoolean stop = new AtomicBoolean();
		synchronized (Frames.class) {
			if (recording != null) throw new Failure("busy", "a recording is already running, stop it first");
			recording = stop;
		}
		try {
			double seconds = call.args.number("seconds", 0.05, 3600, 3600);
			if (call.args.flag("fixed", false)) {
				int fps = call.args.integer("fps", 1, 240, 60);
				return stepped(call, reply, (int) Math.max(1, Math.round(seconds * fps)), fps, true);
			}
			return live(call, reply, seconds, stop);
		} finally {
			recording = null;
		}
	}

	/** Null if none is wanted or there is none to have, which the reply then says. */
	private static Audio.Tap tap(Call call) {
		return call.args.flag("sound", true) ? Audio.tap() : null;
	}

	private static void noSound(Call call, Audio.Tap tap, JsonObject out) {
		if (tap == null && call.args.flag("sound", true)) out.addProperty("sound", ClientBridge.HIDDEN ? "not recorded, because the game has no sound device" : "not recorded, because a game with a window plays it to the user instead");
	}

	/** As the game runs. A frame carries its place in the video, so the encoder can hold one that has no successor yet. */
	private static JsonObject live(Call call, Reply reply, double seconds, AtomicBoolean stop) throws IOException {
		int fps = call.args.integer("fps", 1, 240, 60);
		long total = Math.max(1, Math.round(seconds * fps));
		long before = ClientBridge.TICK.run(call, Frames::count);
		long[] start = {0, 0}, last = {-1};
		AtomicBoolean finished = new AtomicBoolean();
		Obstacles obstacles = new Obstacles();
		long sent = 0, ended = 0;
		int[] size = null;
		try (Audio.Tap tap = tap(call); Grabber grabber = Grabber.open(stage(call.args), crop(call.args), RAW_BACKLOG, before, time -> {
			if (finished.get()) return -1;
			if (last[0] < 0) {
				start[1] = GameClock.nanos();
				start[0] = time;
			}
			long index = (time - start[0]) * fps / 1_000_000_000L;
			if (index <= last[0] || index >= total) return -1;
			obstacles.look();
			return last[0] = index;
		})) {
			while (true) {
				Grabber.Frame frame;
				try {
					frame = grabber.poll(20);
				} catch (InterruptedException e) {
					throw new Failure("cancelled", "the caller disconnected");
				}
				if (frame != null) {
					if (size == null) size = begin(reply, frame, fps);
					if (frame.width() != size[0] || frame.height() != size[1]) throw new Failure("resized", "the window changed size, which ends a recording");
					reply.raw(frame.index(), frame.pixels());
					sent++;
				}
				if (tap != null && size != null) tap.send(reply, start[1]);
				long now = System.nanoTime();
				if (ended == 0 && start[0] != 0 && (stop.get() || now - start[0] >= seconds * 1e9)) {
					ended = now;
					finished.set(true);
				}
				// Frames taken before the end may still be on their way.
				if (ended != 0 && grabber.drained() || call.remainingNanos() <= 0) break;
			}
			if (ended == 0) ended = System.nanoTime();
			JsonObject out = new JsonObject();
			// The video lasts until the end even if the last frame was drawn earlier.
			out.addProperty("frames", Math.min(total, Math.max(last[0] + 1, (ended - start[0]) * fps / 1_000_000_000L)));
			out.addProperty("drawn", sent);
			out.addProperty("dropped", grabber.dropped().size());
			if (tap != null && size != null) tap.finish(reply, start[1], start[1] + ended - start[0]);
			noSound(call, tap, out);
			obstacles.tell(out);
			return out;
		}
	}

	private static int[] begin(Reply reply, Grabber.Frame frame, int fps) throws IOException {
		JsonObject about = new JsonObject();
		about.addProperty("width", frame.width());
		about.addProperty("height", frame.height());
		about.addProperty("fps", fps);
		reply.about(about);
		return new int[] {frame.width(), frame.height()};
	}

	/** One frame for every step of the game's clock, however long each takes. */
	private static JsonObject stepped(Call call, Reply reply, int wanted, int videoFps, boolean raw) throws IOException {
		int fps = raw ? videoFps : call.args.integer("fps", 1, 240, 60);
		AtomicBoolean stop = raw ? recording : new AtomicBoolean();
		ClientBridge.TICK.run(call, ClientBridge::inWorld);
		if (!World.loaded()) throw GameThread.notReady("server");
		// The next frame wanted: any after this many. Then its place in the result.
		long[] next = {Long.MAX_VALUE, -1};
		long started = System.nanoTime();
		Obstacles obstacles = new Obstacles();
		int sent = 0;
		int[] size = null;
		JsonObject out = new JsonObject();
		// The render thread copies one frame after each step and none in between.
		try (Audio.Tap tap = raw ? tap(call) : null; Stepper stepper = new Stepper(call); Grabber grabber = Grabber.open(stage(call.args), crop(call.args), STEPPED_BACKLOG, 0, time -> {
			synchronized (next) {
				if (count <= next[0]) return -1;
				next[0] = Long.MAX_VALUE;
				obstacles.look();
				return next[1];
			}
		})) {
			if (call.args.has("seed")) {
				int seed = call.args.integer("seed", 0, Integer.MAX_VALUE);
				stepper.align();
				Randomness.seed(call, seed);
				// Textures and light restart with a tick, and the first frame should show that.
				stepper.step(50_000_000);
			}
			int copied = 0;
			long begun = stepper.now();
			while (sent < copied || copied < wanted && !stop.get()) {
				if (copied < wanted && !stop.get()) {
					// The remainder is spread out, so a second is exactly a second.
					long number = stepper.step((copied + 1) * 1_000_000_000L / fps - copied * 1_000_000_000L / fps);
					synchronized (next) {
						next[0] = number;
						next[1] = copied;
					}
					grabber.awaitCopy(call);
					copied++;
					// The pixels take a few frames to arrive. The game goes on meanwhile, up to a point.
					if (copied - sent < STEPPED_BACKLOG - 1 && grabber.empty()) continue;
				}
				Grabber.Frame frame = take(call, grabber);
				if (raw) {
					if (size == null) size = begin(reply, frame, fps);
					if (frame.width() != size[0] || frame.height() != size[1]) throw new Failure("resized", "the window changed size, which ends a recording");
					reply.raw(frame.index(), frame.pixels());
					if (tap != null) tap.send(reply, begun);
				} else {
					JsonObject about = about(frame);
					about.addProperty("time_ms", World.round(frame.index() * 1000.0 / fps));
					reply.image(about, encode(frame));
				}
				sent++;
			}
			if (tap != null) tap.finish(reply, begun, stepper.now());
			if (raw) noSound(call, tap, out);
		}
		out.addProperty("frames", sent);
		out.addProperty("fixed_fps", fps);
		out.addProperty("elapsed_ms", (System.nanoTime() - started) / 1_000_000);
		if (!raw) out.add("dropped", new JsonArray());
		obstacles.tell(out);
		return out;
	}

	private static JsonObject stopRecording() {
		AtomicBoolean stop = recording;
		if (stop == null) throw new Failure("not_recording", "no recording is running");
		stop.set(true);
		JsonObject out = new JsonObject();
		out.addProperty("stopping", true);
		return out;
	}

	// Timing.

	private static final Timings INTERVALS = new Timings(1200), WORK = new Timings(1200), GPU = new Timings(1200);
	private static long lastFrame;

	/** Frame times, in milliseconds, of the newest frames. */
	static JsonObject timing(long newest) {
		JsonObject out = new JsonObject();
		JsonObject between = INTERVALS.summary(newest, 17, 34, 100), work = WORK.summary(newest), gpu = GPU.summary(newest);
		if (between != null) out.add("frame_ms", between);
		if (work != null) out.add("cpu_ms", work);
		if (gpu != null) out.add("gpu_ms", gpu);
		return out;
	}

	static JsonObject await(Call call) {
		try (RenderOnDemand.Hold hold = RenderOnDemand.hold(call)) {
			return measure(call);
		}
	}

	/** Draws for a second, because there are no recent frames to tell about. */
	static JsonObject sample(Call call) {
		try (RenderOnDemand.Hold hold = RenderOnDemand.hold(call)) {
			long[] first = {-1, 0};
			return ClientBridge.FRAME.await(call, () -> "no frame was drawn", () -> {
				long now = System.nanoTime();
				if (first[0] < 0) {
					first[0] = count;
					first[1] = now;
				}
				long drawn = count - first[0], took = now - first[1];
				if (drawn < 2 || took < 1_000_000_000L) return null;
				JsonObject out = new JsonObject();
				out.addProperty("fps", Math.round(drawn * 1e9 / took));
				out.addProperty("fps_window_ms", took / 1_000_000);
				out.addProperty("rendering", "on_demand");
				timing(Math.min(1200, drawn)).entrySet().forEach(entry -> out.add(entry.getKey(), entry.getValue()));
				return out;
			});
		}
	}

	private static JsonObject measure(Call call) {
		int frames = call.args.integer("frames", 1, 100_000);
		long first = ClientBridge.TICK.run(call, Frames::count) + 1;
		ClientBridge.FRAME.await(call, () -> "only " + Math.max(0, count - first) + " of " + frames + " frames were drawn", () -> count >= first + frames ? Boolean.TRUE : null);
		return ClientBridge.TICK.run(call, () -> {
			JsonObject out = timing(Math.min(1200, frames));
			out.addProperty("frames", frames);
			out.addProperty("frame", count);
			return out;
		});
	}
}
