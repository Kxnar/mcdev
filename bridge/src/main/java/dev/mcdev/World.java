package dev.mcdev;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;

/** The one test world this run owns, and the server thread that simulates it. */
public final class World {
	public static final String NAME = "mcdev";
	/** Chunks kept loaded around the origin on a dedicated server, which has no player to load them. */
	private static final int TEST_AREA_RADIUS = 1;
	private static final int WINDOW = 100;

	private static volatile MinecraftServer server;
	private static volatile boolean owned;
	/** Whether the server is ours but is saving and about to end, by itself or after a crash. Nothing may drive it any more. */
	private static volatile boolean closing;
	private static volatile boolean entered;
	private static volatile CompletableFuture<Boolean> stopped = new CompletableFuture<>();
	public static final GameThread THREAD = new GameThread("server", () -> server);

	// Server thread only.
	private static long lastTick = -1;
	private static final long[] tickTimes = new long[WINDOW];
	private static int tickTimeCount;

	private World() {
	}

	// Hooks, called by mixins on the server thread.

	public static void started(MinecraftServer started) {
		if (!Bridge.ACTIVE) return;
		Path world = started.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
		Path run = Bridge.runDirectory();
		boolean isOwned = world.equals(run.resolve("client/saves").resolve(NAME)) || world.equals(run.resolve("server").resolve(NAME));
		Bridge.EVENTS.reset();
		lastTick = -1;
		tickTimeCount = 0;
		TICKS.clear();
		stopped = new CompletableFuture<>();
		closing = false;
		// Whoever sees the server also sees whose it is.
		owned = isOwned;
		server = started;
		entered |= isOwned;
		if (!isOwned) {
			Bridge.LOGGER.warn("Ignoring {}: only the test world can be driven", world);
			return;
		}
		if (tick(started) == 0) {
			// A fresh world holds still, so observations repeat. Any of these can be changed with /gamerule.
			Mc.holdStill(started);
		}
		if (started.isDedicatedServer()) {
			for (int x = -TEST_AREA_RADIUS; x <= TEST_AREA_RADIUS; x++) {
				for (int z = -TEST_AREA_RADIUS; z <= TEST_AREA_RADIUS; z++) started.overworld().setChunkForced(x, z, true);
			}
		}
	}

	/** The end of one pass of the server loop. It also runs while the world is paused or frozen. */
	public static void endTick(MinecraftServer ticked) {
		if (ticked != server) return;
		long tick = tick(ticked);
		if (tick != lastTick) {
			lastTick = tick;
			tickTimes[tickTimeCount++ % WINDOW] = System.nanoTime();
		}
		THREAD.boundary();
	}

	public static void stopping(MinecraftServer stopping) {
		if (stopping != server) return;
		if (owned) {
			Tweaks.restoreAll(false);
			// First, so that nobody sees a world that is neither.
			closing = true;
		}
		owned = false;
		THREAD.failAll(new Failure("world_closed", "the test world closed"));
		Bridge.EVENTS.reset();
	}

	public static void stopped(MinecraftServer done, boolean saved) {
		if (done != server) return;
		server = null;
		// After that, so that whoever still had the server can tell that it is gone. The next world may be someone else's.
		closing = false;
		//? if <1.20.5
		/*Ticks.ACTIVE.reset();*/
		stopped.complete(saved);
	}

	public static CompletableFuture<Boolean> whenStopped() {
		return stopped;
	}

	/** How long the last ticks took to run. */
	private static final Timings TICKS = new Timings(1200);
	private static long tickStarted;
	private static boolean working;

	public static void beginWork() {
		tickStarted = System.nanoTime();
		working = true;
	}

	public static void endWork() {
		TICKS.add(System.nanoTime() - tickStarted);
		working = false;
	}

	/** Whether the tick under way took longer than one should. */
	public static boolean workedLong() {
		return working && System.nanoTime() - tickStarted > 50_000_000;
	}

	/** Whether a tick is under way. The server also runs other work in the middle of one. */
	static boolean working() {
		return working;
	}

	/** The running server, whether or not it may be driven, or null. */
	static MinecraftServer current() {
		return server;
	}

	// Access from the server thread.

	public static boolean loaded() {
		return server != null && owned;
	}

	/** The world is about to be replaced, which counts as opening it for the first time. */
	public static void forget() {
		entered = false;
	}

	/** Whether the test world has been open since the game started. */
	public static boolean entered() {
		return entered;
	}

	public static MinecraftServer server() {
		MinecraftServer current = server;
		if (current == null) throw GameThread.notReady("server");
		if (!owned) {
			Failure why = notOwned();
			// It may have closed since the first line.
			throw server == current ? why : GameThread.notReady("server");
		}
		return current;
	}

	/** Why the world that is open may not be driven. For one that closes, the CLI looks whether the game crashed. */
	public static Failure notOwned() {
		if (closing) return new Failure("world_closed", "the test world is closing");
		return new Failure("not_test_world", "the game is not in the test world this run owns");
	}

	public static long tick(MinecraftServer of) {
		return of.overworld().getGameTime();
	}

	public static boolean ready() {
		if (!loaded() || !server.isReady()) return false;
		if (!server.isDedicatedServer()) return true;
		for (int x = -TEST_AREA_RADIUS; x <= TEST_AREA_RADIUS; x++) {
			for (int z = -TEST_AREA_RADIUS; z <= TEST_AREA_RADIUS; z++) {
				if (!server.overworld().isPositionEntityTicking(new ChunkPos(x, z).getWorldPosition())) return false;
			}
		}
		return true;
	}

	public static void awaitServerReady(Call call) {
		// The server thread may not exist yet, so its boundaries cannot be the only trigger.
		while (!loaded()) {
			if (call.remainingNanos() <= 0) throw new Failure("timeout", "the test world did not finish loading");
			try {
				Thread.sleep(50);
			} catch (InterruptedException e) {
				throw new Failure("cancelled", "the caller disconnected");
			}
		}
		THREAD.await(call, () -> "the test chunks did not finish loading", () -> ready() ? Boolean.TRUE : null);
	}

	/** The local test player, or null on a server without one. */
	public static ServerPlayer playerOrNull() {
		var players = server().getPlayerList().getPlayers();
		return players.isEmpty() ? null : players.get(0);
	}

	public static ServerPlayer player() {
		ServerPlayer player = playerOrNull();
		if (player == null) throw new Failure("player_required", "this needs a player and none is in the world");
		return player;
	}

	public static ServerLevel level(Args args) {
		if (args.has("dimension")) {
			Identifier id = args.id("dimension");
			ServerLevel level = server().getLevel(ResourceKey.create(Registries.DIMENSION, id));
			if (level == null) throw new Failure("not_found", "no dimension " + id);
			return level;
		}
		ServerPlayer player = playerOrNull();
		return player == null ? server().overworld() : (ServerLevel) player.level();
	}

	/** Reads never generate or load a chunk. */
	public static void requireLoaded(Level level, BlockPos pos) {
		if (!level.isInWorldBounds(pos)) throw new Failure("out_of_world", pos.toShortString() + " is outside the world");
		if (!Reads.isLoaded(level, pos)) throw new Failure("not_loaded", "the chunk at " + pos.toShortString() + " is not loaded");
	}

	public static JsonObject performance() {
		MinecraftServer current = server();
		JsonObject out = new JsonObject();
		int count = Math.min(tickTimeCount, WINDOW);
		long newest = count == 0 ? 0 : tickTimes[(tickTimeCount - 1) % WINDOW];
		long oldest = count == 0 ? 0 : tickTimes[tickTimeCount > WINDOW ? tickTimeCount % WINDOW : 0];
		double seconds = (newest - oldest) / 1e9;
		out.addProperty("window_ticks", Math.max(0, count - 1));
		out.addProperty("window_ms", Math.round(seconds * 1000));
		if (count > 1 && seconds > 0) out.addProperty("ticks_per_second", round((count - 1) / seconds));
		out.addProperty("last_tick_ms_ago", count == 0 ? -1 : (System.nanoTime() - newest) / 1_000_000);
		out.addProperty("target_ticks_per_second", Mc.ticks(current).tickrate());
		out.addProperty("average_tick_ms", round(Mc.averageTickMs(current)));
		JsonObject times = TICKS.summary(1200, 50);
		if (times != null) out.add("tick_ms", times);
		out.addProperty("frozen", Mc.ticks(current).isFrozen());
		out.addProperty("paused", Mc.paused(current));
		return out;
	}

	public static double round(double value) {
		return Math.round(value * 1000) / 1000.0;
	}
}
