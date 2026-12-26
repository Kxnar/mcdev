package dev.mcdev.client;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import dev.mcdev.Call;
import dev.mcdev.Failure;
import dev.mcdev.GameClock;
import dev.mcdev.Mc;
import dev.mcdev.World;
//? if >=1.20.5 {
import net.minecraft.network.protocol.common.ClientboundPingPacket;
//?} else
/*import net.minecraft.network.protocol.game.ClientboundPingPacket;*/

/**
 * Moves the whole game forward by exact steps, so a recording has the same time between its frames
 * however long each one takes to draw. For every step the server first runs the ticks that are due, the
 * client receives all they sent, and only then does the client's own time move.
 */
public final class Stepper implements AutoCloseable {
	/** Far from any ID the game would use. */
	private static final AtomicInteger FENCES = new AtomicInteger(0x6D630000);
	private static volatile Fence waiting;

	/** Set off by a marker the server sends after everything else of a step. */
	private record Fence(int id, long time, CompletableFuture<Long> passed) {
	}

	private final Call call;
	private long now;

	Stepper(Call call) {
		this.call = call;
		this.now = GameClock.hold();
	}

	/** Starts both halves at the beginning of a tick, so ticks fall on the same frames of every recording. */
	void align() {
		this.step(Math.floorMod(-this.now, 1_000_000L));
		long start = this.now;
		World.THREAD.run(this.call, () -> {
			Mc.startTick(World.server(), start);
			return true;
		});
		ClientBridge.TICK.run(this.call, () -> {
			ClientMc.startTick(start / 1_000_000);
			return true;
		});
	}

	/** Called on the client thread when a marker arrives. Moving the client's time right here saves a frame a step. */
	public static void fence(int id) {
		Fence fence = waiting;
		if (fence == null || fence.id != id) return;
		waiting = null;
		GameClock.advanceClient(fence.time);
		fence.passed.complete(Frames.count());
	}

	/** The game's time after the last step. */
	long now() {
		return this.now;
	}

	/** Returns the number of the last frame that may still show the time before. */
	long step(long nanos) {
		this.now += nanos;
		GameClock.advanceServer(this.call, this.now);
		Fence fence = new Fence(0x6D630000 | FENCES.incrementAndGet() & 0xFFFF, this.now, new CompletableFuture<>());
		waiting = fence;
		World.THREAD.run(this.call, () -> {
			World.player().connection.send(new ClientboundPingPacket(fence.id));
			return true;
		});
		try {
			return fence.passed.get(Math.max(0, this.call.remainingNanos()), TimeUnit.NANOSECONDS);
		} catch (InterruptedException e) {
			throw new Failure("cancelled", "the caller disconnected");
		} catch (ExecutionException | TimeoutException e) {
			throw new Failure("timeout", "the client did not receive the server's changes");
		}
	}

	@Override
	public void close() {
		waiting = null;
		GameClock.release();
	}
}
