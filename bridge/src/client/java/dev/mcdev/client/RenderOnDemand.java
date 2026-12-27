package dev.mcdev.client;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import dev.mcdev.Bridge;
import dev.mcdev.Call;
import dev.mcdev.Randomness;
import dev.mcdev.Trace;
import dev.mcdev.World;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;

/**
 * Leaves out frames nobody looks at, in a headless run that asks for it. On Windows that is one with a hidden window. The game loop, ticks, packets,
 * light and the camera go on as always. Anything that needs frames gets ordinary ones for as long as it
 * runs, after the terrain that changed meanwhile was built.
 */
public final class RenderOnDemand {
	private static final String ASKED = System.getProperty("mcdev.render", "");
	/** Off for good if the game turns out not to work this way. */
	private static volatile boolean enabled = Bridge.ACTIVE && (ClientBridge.HEADLESS || ClientBridge.HIDDEN && Bridge.WINDOWS) && ASKED.equals("demand");

	/** One frame a second bounds what the game and mods put off until the next one. */
	private static final long LONGEST_GAP = 1_000_000_000L;
	/** The loop turns this often without frames. A request wakes it at once. */
	private static final long PAUSE = 10_000_000L;
	/** Drawn after a world, a screen or an overlay changed. */
	private static final int AFTERWARDS = 10;

	private static final int QUIET_FRAMES = 10;
	private static final long QUIET_NANOS = 150_000_000L, LONGEST_WARMUP = 5_000_000_000L, LONGEST_MOVING = 1_000_000_000L;

	private static final AtomicInteger HOLDS = new AtomicInteger();
	/** Whether frames were left out since the terrain was last known to be complete. */
	private static volatile boolean stale;

	// Render thread only.
	private static boolean skipped, moving;
	private static Object level;
	private static int afterwards;
	private static long lastDrawn;

	static {
		if (Bridge.ACTIVE && !ASKED.isEmpty()) {
			if (enabled) Bridge.LOGGER.info("mcdev draws frames on demand");
			else Bridge.LOGGER.warn("mcdev draws every frame: mcdev.render={} needs a headless client and the value demand", ASKED);
		}
	}

	private RenderOnDemand() {
	}

	static boolean enabled() {
		return enabled;
	}

	// Hooks on the render thread.

	/** Called in place of drawing. Returns whether to leave this frame out, after a short rest. */
	public static boolean skip(boolean inGame) {
		skipped = false;
		if (!enabled || !inGame || wanted()) return false;
		// Drawing uses chance of its own, and so does what is done here instead.
		Randomness.drawing(true);
		moving = true;
		try {
			ClientMc.withoutFrame();
		} catch (RuntimeException | LinkageError e) {
			Bridge.LOGGER.warn("mcdev draws every frame from now on, because the game cannot go on without", e);
			enabled = false;
			return false;
		} finally {
			moving = false;
			Randomness.drawing(false);
		}
		skipped = true;
		stale = true;
		Frames.skipped();
		LockSupport.parkNanos(PAUSE);
		return true;
	}

	/** Whether the frame of this turn of the loop was left out. */
	public static boolean skipped() {
		return skipped;
	}

	/** Whether the camera is being moved without a frame around it. */
	static boolean moving() {
		return moving;
	}

	static void drawn() {
		lastDrawn = System.nanoTime();
	}

	private static boolean wanted() {
		Minecraft minecraft = Minecraft.getInstance();
		// Screens notice the pointer, and may do more, while they are drawn.
		if (minecraft.level == null || minecraft.player == null || !World.loaded() || ClientMc.screen() != null || ClientMc.overlay() != null || minecraft.level != level) {
			level = minecraft.level;
			afterwards = AFTERWARDS;
			return true;
		}
		if (afterwards > 0) {
			afterwards--;
			return true;
		}
		return HOLDS.get() > 0 || View.travelling() || ClientBridge.FRAME.awaited() || Grabber.any() || Trace.running() || System.nanoTime() - lastDrawn >= LONGEST_GAP;
	}

	// Requests.

	/** Every frame is drawn while one of these is open. */
	interface Hold extends AutoCloseable {
		@Override
		void close();
	}

	/** Returns once frames look as they would had none been left out. */
	static Hold hold(Call call) {
		if (!enabled) return () -> { };
		HOLDS.incrementAndGet();
		try {
			if (stale) warmUp(call);
		} catch (RuntimeException | Error e) {
			HOLDS.decrementAndGet();
			throw e;
		}
		return HOLDS::decrementAndGet;
	}

	/** Sections are found, built and uploaded over several frames, each of which may reveal more. */
	private static void warmUp(Call call) {
		long begun = System.nanoTime(), longest = Math.min(LONGEST_WARMUP, call.remainingNanos() / 2);
		long[] changed = {begun};
		int[] quiet = {0};
		Map<Object, Object> known = new IdentityHashMap<>();
		Vec3[] view = {null, null};
		ClientBridge.FRAME.await(call, () -> "the terrain is still being drawn", () -> {
			if (Minecraft.getInstance().level == null) return Boolean.TRUE;
			ClientMc.active();
			ClientMc.endFades();
			long now = System.nanoTime();
			Vec3 position = ClientMc.cameraPosition(), forward = ClientMc.cameraForward();
			boolean moved = view[0] != null && !(position.equals(view[0]) && forward.equals(view[1]));
			view[0] = position;
			view[1] = forward;
			if (ClientMc.terrainRests(known, moved)) {
				quiet[0]++;
			} else {
				changed[0] = now;
				quiet[0] = 0;
			}
			// Terrain that never rests, such as a machine changing blocks, is drawn as it is. A view that moves over
			// terrain nobody has seen waits less, because it would show some of that unfinished anyway.
			if ((quiet[0] < QUIET_FRAMES || now - changed[0] < QUIET_NANOS) && now - begun < (moved ? Math.min(longest, LONGEST_MOVING) : longest)) return null;
			stale = false;
			return Boolean.TRUE;
		});
	}
}
