package dev.mcdev;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;

/**
 * Makes chance repeat. From one seed on, the server and the client each draw every random number of the
 * game from a sequence of their own, so what one of them does cannot shift what the other gets.
 */
public final class Randomness {
	/** Much of the game runs every few ticks, offset by an entity's ID. All common intervals divide this. */
	private static final int PERIOD = 240;

	private static final class Sequence {
		final Thread thread = Thread.currentThread();
		/** Used by that thread only. */
		private long state;

		Sequence(long seed) {
			this.state = mix(seed);
		}

		long next() {
			this.state += 0x9E3779B97F4A7C15L;
			return mix(this.state);
		}
	}

	private static volatile Sequence server, client;
	/** Differs each time, so entities of one repeat are not taken for those of the last. */
	private static volatile long repeat = System.nanoTime();
	/** Client thread only. */
	private static boolean drawing;
	/** For entities the client makes itself. They only keep these IDs until the server's arrive. Client thread only. */
	private static int clientId = -1_000_000_000;

	private Randomness() {
	}

	private static long mix(long value) {
		value = (value ^ value >>> 30) * 0xBF58476D1CE4E5B9L;
		value = (value ^ value >>> 27) * 0x94D049BB133111EBL;
		return value ^ value >>> 31;
	}

	private static Sequence mine() {
		Thread thread = Thread.currentThread();
		Sequence sequence = server;
		if (sequence != null && sequence.thread == thread) return sequence;
		sequence = client;
		return sequence != null && sequence.thread == thread && !drawing ? sequence : null;
	}

	/** How many frames are drawn depends on the machine, so what they use must not count. Client thread only. */
	public static void drawing(boolean begins) {
		drawing = begins;
	}

	/** Whether the current thread draws from a seed. */
	public static boolean seeded() {
		return mine() != null;
	}

	/** The current thread's next number. */
	public static long next() {
		return mine().next();
	}

	/** The game refuses an entity whose UUID is in use, and those of an earlier repeat may still be around. */
	public static UUID unique(UUID id) {
		if (!seeded()) return id;
		// Leaves the bits that say what kind of UUID it is.
		return new UUID(id.getMostSignificantBits() ^ mix(repeat) & 0xFFFFFFFFFFFF0FFFL, id.getLeastSignificantBits());
	}

	/** In a single-player game both halves count entities together, so IDs depend on which gets there first. */
	public static int entityId(AtomicInteger counter) {
		Sequence sequence = client;
		return sequence != null && sequence.thread == Thread.currentThread() ? --clientId : counter.incrementAndGet();
	}

	/** Particles take much of their chance from Math.random(), whose generator all threads share. */
	@SuppressWarnings({"deprecation", "removal"})
	static void init() {
		try {
			Field field = Class.forName("java.lang.Math$RandomNumberGeneratorHolder").getDeclaredField("randomNumberGenerator");
			Field unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
			unsafe.setAccessible(true);
			sun.misc.Unsafe memory = (sun.misc.Unsafe) unsafe.get(null);
			memory.putObjectVolatile(memory.staticFieldBase(field), memory.staticFieldOffset(field), new Random() {
				@Override
				protected int next(int bits) {
					Sequence sequence = mine();
					return sequence == null ? super.next(bits) : (int) (sequence.next() >>> 64 - bits);
				}
			});
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			Bridge.LOGGER.warn("Math.random() cannot be seeded: {}", e.toString());
		}
	}

	/** Pause first, or stop the game's clock, for a result that does not depend on when this arrives. */
	public static JsonObject seed(Call call, int seed) {
		JsonObject out = World.THREAD.run(call, () -> seedServer(World.server(), seed));
		if (Router.hasClient()) Router.seedClient(call, seed);
		return out;
	}

	private static JsonObject seedServer(MinecraftServer running, int seed) {
		// Before the sequence starts: a class loaded for the first time may draw from it.
		List<RandomSource> shared = Mc.sharedRandoms(running);
		Sequence sequence = new Sequence(2L * seed);
		server = sequence;
		repeat++;
		int count = 0;
		for (ServerLevel level : running.getAllLevels()) {
			level.getRandom().setSeed(sequence.next());
			level.randValue = (int) sequence.next();
			count += entities(level.getAllEntities());
			Mc.seedLoot(level, (int) sequence.next());
			Mc.soundRandom(level).setSeed(sequence.next());
		}
		shared.forEach(random -> random.setSeed(sequence.next()));
		// The same distance from the next multiple of any interval, whenever this happens.
		running.overworld().serverLevelData.setGameTime(up(World.tick(running)));
		Mc.entityCounter().updateAndGet(last -> (int) up(last));
		align(running);
		JsonObject out = new JsonObject();
		out.addProperty("seed", seed);
		out.addProperty("tick", World.tick(running));
		out.addProperty("entities", count);
		return out;
	}

	/** Starts the client's sequence. Call it on the client thread. */
	public static void seedClient(int seed) {
		client = new Sequence(2L * seed + 1);
	}

	/** Seeds every entity. However many there are, the current thread's sequence moves on by one. */
	public static int entities(Iterable<? extends Entity> all) {
		Sequence seeds = new Sequence(next());
		List<Entity> sorted = new ArrayList<>();
		all.forEach(sorted::add);
		sorted.sort(Comparator.comparingInt(Entity::getId));
		for (Entity entity : sorted) entity.random.setSeed(seeds.next());
		return sorted.size();
	}

	private static long up(long value) {
		return Math.floorDiv(value + PERIOD - 1, PERIOD) * PERIOD;
	}

	/** The server counts its passes even while the world is frozen. Keeps that count in step with the world. */
	static void align(MinecraftServer running) {
		Sequence sequence = server;
		if (sequence == null || sequence.thread != Thread.currentThread()) return;
		running.tickCount += (int) Math.floorMod(World.tick(running) - running.tickCount, (long) PERIOD);
	}
}
