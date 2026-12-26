package dev.mcdev;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import net.minecraft.server.MinecraftServer;

/**
 * The clock the game reads. It is the game's own until a fixed-step recording holds it, when the server
 * and everything else each see a time that only moves when told to. Afterwards it runs on from there.
 */
public final class GameClock {
	private static java.util.function.LongSupplier real = System::nanoTime;
	private static volatile long offset;
	private static volatile boolean held;
	private static volatile long serverNow, otherNow;

	private GameClock() {
	}

	/** Called once, after the game chose its source. */
	public static void install() {
		real = Mc.clock();
		Mc.clock(GameClock::nanos);
	}

	public static long nanos() {
		if (!held) return real.getAsLong() + offset;
		MinecraftServer server = World.current();
		return server != null && server.isSameThread() ? serverNow : otherNow;
	}

	public static boolean held() {
		return held;
	}

	/** Stops time. Returns the moment it stopped at. */
	public static synchronized long hold() {
		if (held) throw new Failure("busy", "another recording already controls the game's clock");
		long now = nanos();
		serverNow = otherNow = now;
		held = true;
		return now;
	}

	public static synchronized void release() {
		if (!held) return;
		offset = Math.max(serverNow, otherNow) - real.getAsLong();
		held = false;
		// The server may be asleep until a time it computed from the held clock.
		MinecraftServer server = World.current();
		if (server != null) server.execute(() -> { });
	}

	/** Moves the server to this moment and waits until it has run every tick due by then. */
	public static void advanceServer(Call call, long to) {
		serverNow = to;
		// Asking wakes the server. Waiting for the end of a tick instead could miss the last one.
		while (!World.THREAD.run(call, () -> !World.working() && !due(Mc.nextTickNanos(World.server()), to))) LockSupport.parkNanos(100_000);
	}

	/** The oldest supported version compares whole milliseconds. */
	private static boolean due(long next, long now) {
		return TimeUnit.NANOSECONDS.toMillis(next) <= TimeUnit.NANOSECONDS.toMillis(now) && next <= now;
	}

	/** Moves the client, and every other thread. */
	public static void advanceClient(long to) {
		otherNow = to;
	}
}
