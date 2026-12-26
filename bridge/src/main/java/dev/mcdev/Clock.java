package dev.mcdev;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;

/** Simulation time, through the game's own tick manager. A tick here is one that advanced the world. */
final class Clock {
	private static final AtomicReference<Call> ACTIVE = new AtomicReference<>();

	private Clock() {
	}

	private static JsonObject status(MinecraftServer server) {
		JsonObject out = new JsonObject();
		out.addProperty("tick", World.tick(server));
		out.addProperty("frozen", Mc.ticks(server).isFrozen());
		return out;
	}

	private static void requireRunningLoop(MinecraftServer server) {
		if (Mc.paused(server)) throw new Failure("game_paused", "the pause menu is open, so no ticks run. Use close first");
	}

	static JsonObject pause(Call call) {
		return Router.exclusively(ACTIVE, call, () -> {
			World.THREAD.run(call, () -> {
				Mc.ticks(World.server()).setFrozen(true);
				return true;
			});
			// The freeze takes effect at the next pass. Return once ticks have really stopped.
			return World.THREAD.await(call, () -> "the world did not stop ticking", () -> {
				MinecraftServer server = World.server();
				return Mc.paused(server) || !Mc.ticks(server).runsNormally() ? status(server) : null;
			});
		});
	}

	static JsonObject resume(Call call) {
		return Router.exclusively(ACTIVE, call, () -> World.THREAD.run(call, () -> {
			MinecraftServer server = World.server();
			Mc.ticks(server).stopStepping();
			Randomness.align(server);
			Mc.ticks(server).setFrozen(false);
			return status(server);
		}));
	}

	static JsonObject step(Call call) {
		int count = call.args.integer("ticks", 1, 72_000, 1);
		return Router.exclusively(ACTIVE, call, () -> {
			long before = World.THREAD.run(call, () -> {
				MinecraftServer server = World.server();
				requireRunningLoop(server);
				var ticks = Mc.ticks(server);
				if (!ticks.isFrozen() || ticks.runsNormally()) throw new Failure("not_paused", "step needs a paused simulation, run pause first");
				long now = World.tick(server);
				Randomness.align(server);
				if (!ticks.stepGameIfPaused(count)) throw new Failure("unsupported", "the game refused to step");
				return now;
			});
			try {
				return World.THREAD.await(call, () -> "the steps did not finish in time and were stopped", () -> {
					MinecraftServer server = World.server();
					var ticks = Mc.ticks(server);
					// The loop pass after the last step runs nothing. Reaching it proves the world stopped by itself.
					if (ticks.isSteppingForward() || ticks.runsNormally()) return null;
					long ran = World.tick(server) - before;
					JsonObject out = status(server);
					out.addProperty("before", before);
					out.addProperty("ran", ran);
					if (ran != count) throw new Failure("unsupported", "asked for " + count + " ticks but " + ran + " ran", out);
					return out;
				});
			} catch (Failure e) {
				World.THREAD.cleanUp(() -> {
					if (World.loaded()) Mc.ticks(World.server()).stopStepping();
				});
				throw e;
			}
		});
	}

	/** Lets this many ticks pass. A paused world runs exactly these and is paused again. */
	static JsonObject pass(Call call) {
		int count = call.args.integer("ticks", 1, 1_728_000);
		boolean paused = World.THREAD.run(call, () -> {
			MinecraftServer server = World.server();
			requireRunningLoop(server);
			return Mc.ticks(server).isFrozen();
		});
		if (paused) return step(call);
		long before = World.THREAD.run(call, () -> World.tick(World.server()));
		return World.THREAD.await(call, () -> "the ticks did not pass in time", () -> {
			MinecraftServer server = World.server();
			requireRunningLoop(server);
			long ran = World.tick(server) - before;
			if (ran < count) {
				if (Mc.ticks(server).isFrozen()) throw new Failure("paused", "the simulation was paused after " + ran + " of " + count + " ticks");
				return null;
			}
			JsonObject out = status(server);
			out.addProperty("before", before);
			out.addProperty("ran", ran);
			return out;
		});
	}

	/** Runs the body with ticks at another rate and puts the previous one back, on the server thread and before any later tick. */
	static JsonObject atRate(Call call, float rate, Supplier<JsonObject> body) {
		return Router.exclusively(ACTIVE, call, () -> {
			float[] previous = {-1};
			try {
				World.THREAD.run(call, () -> {
					MinecraftServer server = World.server();
					requireRunningLoop(server);
					var ticks = Mc.ticks(server);
					if (ticks.isFrozen()) throw new Failure("paused", "the simulation is paused, run resume first or use step");
					if (ticks.isSprinting()) throw new Failure("busy", "a tick sprint is already running");
					previous[0] = ticks.tickrate();
					ticks.setTickRate(rate);
					return true;
				});
				return body.get();
			} finally {
				World.THREAD.cleanUp(() -> {
					if (previous[0] >= 0 && World.loaded()) Mc.ticks(World.server()).setTickRate(previous[0]);
				});
			}
		});
	}

	static JsonObject fastForward(Call call) {
		float rate = (float) call.args.number("rate", 1, 10_000);
		int count = call.args.integer("ticks", 1, 1_728_000);
		return Router.exclusively(ACTIVE, call, () -> {
			float[] previous = {-1};
			// Always on the server thread, so the rate is back before any later tick.
			Runnable restore = () -> {
				if (previous[0] < 0 || !World.loaded()) return;
				Mc.ticks(World.server()).setTickRate(previous[0]);
				previous[0] = -1;
			};
			long started = System.nanoTime();
			try {
				long before = World.THREAD.run(call, () -> {
					MinecraftServer server = World.server();
					requireRunningLoop(server);
					var ticks = Mc.ticks(server);
					if (ticks.isFrozen()) throw new Failure("paused", "the simulation is paused, run resume first or use step");
					if (ticks.isSprinting()) throw new Failure("busy", "a tick sprint is already running");
					previous[0] = ticks.tickrate();
					ticks.setTickRate(rate);
					return World.tick(server);
				});
				return World.THREAD.await(call, () -> "the ticks did not finish in time and the previous rate was restored", () -> {
					MinecraftServer server = World.server();
					long ran = World.tick(server) - before;
					if (ran < count) return null;
					float restored = previous[0];
					restore.run();
					double seconds = (System.nanoTime() - started) / 1e9;
					JsonObject out = status(server);
					out.addProperty("before", before);
					out.addProperty("ran", ran);
					out.addProperty("elapsed_ms", Math.round(seconds * 1000));
					out.addProperty("ticks_per_second", World.round(ran / seconds));
					out.addProperty("restored_rate", restored);
					return out;
				});
			} finally {
				World.THREAD.cleanUp(restore);
			}
		});
	}
}
