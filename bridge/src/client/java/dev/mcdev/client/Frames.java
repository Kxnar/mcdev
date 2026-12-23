package dev.mcdev.client;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.channels.Channels;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import dev.mcdev.Args;
import dev.mcdev.Call;
import dev.mcdev.Failure;
import dev.mcdev.Reply;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

/** Completed frames, read back from the game's own framebuffer. */
final class Frames {
	/** Frames captured but not yet sent. More than this are dropped so a slow reader cannot exhaust memory. */
	private static final int BACKLOG = 32;

	private enum Action { SHOT, CAPTURE, ORBIT, POSE, CAMERA_RESET, HITBOXES, CHUNK_BORDERS, HIGHLIGHT, CLEAR_HIGHLIGHTS }

	private record Frame(long number, long timeNanos, NativeImage image) {
	}

	private static volatile long count;

	private Frames() {
	}

	/** Called on the render thread when a frame has been drawn. */
	static void completed() {
		count++;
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
			case SHOT -> args.only("crop");
			case CAPTURE -> args.only("crop", "frames");
			case ORBIT -> args.only("pos", "distance", "yaw", "pitch", "speed", "seconds");
			case POSE -> args.only("at", "yaw", "pitch", "seconds");
			case CAMERA_RESET, CLEAR_HIGHLIGHTS -> args.only();
			case HITBOXES, CHUNK_BORDERS -> args.only("on", "seconds");
			case HIGHLIGHT -> args.only("pos", "uuid", "seconds");
		}
		return switch (action) {
			case SHOT -> shot(call, reply);
			case CAPTURE -> capture(call, reply);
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

	private static void requireInside(int[] crop, RenderTarget target) {
		if (crop != null && (crop[0] + crop[2] > target.width || crop[1] + crop[3] > target.height)) {
			throw Failure.badRequest("crop is outside the " + target.width + "x" + target.height + " framebuffer");
		}
	}

	private static byte[] encode(NativeImage image, int[] crop) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (NativeImage part = crop == null ? null : new NativeImage(crop[2], crop[3], false)) {
			if (part != null) image.copyRect(part, crop[0], crop[1], 0, 0, crop[2], crop[3], false, false);
			if (!(part == null ? image : part).writeToChannel(Channels.newChannel(out))) throw new Failure("unavailable", "the frame could not be encoded");
		}
		return out.toByteArray();
	}

	private static JsonObject about(Frame frame, int[] crop) {
		JsonObject out = new JsonObject();
		out.addProperty("frame", frame.number);
		out.addProperty("width", crop == null ? frame.image.getWidth() : crop[2]);
		out.addProperty("height", crop == null ? frame.image.getHeight() : crop[3]);
		return out;
	}

	private static JsonElement shot(Call call, Reply reply) throws IOException {
		int[] crop = crop(call.args);
		long before = ClientBridge.TICK.run(call, Frames::count);
		// Whoever arrives second closes the image if the request gave up before the readback finished.
		CompletableFuture<Frame> readback = new CompletableFuture<>();
		ClientBridge.FRAME.await(call, () -> "no frame was drawn", () -> {
			if (count <= before) return null;
			RenderTarget target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
			requireInside(crop, target);
			long number = count, time = System.nanoTime();
			Screenshot.takeScreenshot(target, image -> {
				if (!readback.complete(new Frame(number, time, image))) image.close();
			});
			return true;
		});
		Frame frame;
		try {
			frame = readback.get(Math.max(0, call.remainingNanos()), TimeUnit.NANOSECONDS);
		} catch (TimeoutException | InterruptedException e) {
			if (!readback.cancel(false)) readback.join().image.close();
			throw e instanceof TimeoutException ? new Failure("timeout", "the frame was not read back in time") : new Failure("cancelled", "the caller disconnected");
		} catch (ExecutionException e) {
			throw new IllegalStateException(e);
		}
		try (NativeImage image = frame.image) {
			JsonObject about = about(frame, crop);
			reply.image(about, encode(image, crop));
			return about;
		}
	}

	private static JsonElement capture(Call call, Reply reply) throws IOException {
		int[] crop = crop(call.args);
		int wanted = call.args.integer("frames", 1, 600, 60);
		BlockingQueue<Frame> ready = new ArrayBlockingQueue<>(BACKLOG);
		AtomicInteger backlog = new AtomicInteger();
		AtomicInteger pending = new AtomicInteger();
		boolean[] closed = {false};
		int[] seen = {0};
		JsonArray dropped = new JsonArray();
		long before = ClientBridge.TICK.run(call, Frames::count);
		long started = System.nanoTime();

		// Asked at every frame until enough have gone by. The request thread encodes and sends meanwhile.
		CompletableFuture<Void> finished = new CompletableFuture<>();
		Thread sampler = Thread.ofVirtual().start(() -> {
			try {
				ClientBridge.FRAME.await(call, () -> "only " + seen[0] + " of " + wanted + " frames were drawn", () -> {
					if (count <= before) return null;
					RenderTarget target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
					requireInside(crop, target);
					long number = count, time = System.nanoTime();
					if (backlog.incrementAndGet() > BACKLOG) {
						backlog.decrementAndGet();
						dropped.add(number);
					} else {
						pending.incrementAndGet();
						Screenshot.takeScreenshot(target, image -> {
							synchronized (closed) {
								if (closed[0] || !ready.offer(new Frame(number, time, image))) image.close();
							}
							pending.decrementAndGet();
						});
					}
					return ++seen[0] >= wanted ? Boolean.TRUE : null;
				});
				finished.complete(null);
			} catch (Throwable t) {
				finished.completeExceptionally(t);
			}
		});
		int sent = 0;
		try {
			while (true) {
				Frame frame = ready.poll(20, TimeUnit.MILLISECONDS);
				if (frame == null) {
					if (finished.isCompletedExceptionally()) throw finished.exceptionNow() instanceof RuntimeException e ? e : new IllegalStateException(finished.exceptionNow());
					if (finished.isDone() && pending.get() == 0 && ready.isEmpty()) break;
					if (call.remainingNanos() <= 0) throw new Failure("timeout", "the frames were not read back in time");
					continue;
				}
				try (NativeImage image = frame.image) {
					JsonObject about = about(frame, crop);
					about.addProperty("time_ms", (frame.timeNanos - started) / 1e6);
					reply.image(about, encode(image, crop));
					sent++;
				}
				backlog.decrementAndGet();
			}
		} catch (InterruptedException e) {
			throw new Failure("cancelled", "the caller disconnected");
		} finally {
			sampler.interrupt();
			synchronized (closed) {
				closed[0] = true;
				for (Frame frame; (frame = ready.poll()) != null;) frame.image.close();
			}
		}
		JsonObject out = new JsonObject();
		out.addProperty("frames", sent);
		out.add("dropped", dropped);
		return out;
	}
}
