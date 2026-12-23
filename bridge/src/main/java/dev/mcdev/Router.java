package dev.mcdev;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Sends each tool call to the code that runs it. */
public final class Router {
	private enum Target { SUMMARY, PLAYER, BLOCK, INVENTORY, ENTITY, EVENTS, TARGET, ENVIRONMENT, REGION, NEARBY, NBT, COMPONENTS, REGISTRY, TAG, RECIPE, RESOURCE, PERFORMANCE }

	private enum Side { SERVER, CLIENT }

	private enum WorldAction { COMMAND, TELEPORT, SETBLOCK, GIVE, SAVE, STOP }

	private enum WaitFor { READY, SCREEN, BLOCK, EVENT, PAUSE, STEP, RESUME, TICK_RATE }

	private enum ReloadAction { ASSETS, DATA, TWEAK_LIST, TWEAK_SET, TWEAK_RESET }

	private static volatile ClientSide client;
	/** The request currently changing something. Reads and waits do not take part. */
	private static final AtomicReference<Call> MUTATION = new AtomicReference<>();
	private static volatile boolean stopping;

	private Router() {
	}

	public static void setClient(ClientSide side) {
		client = side;
	}

	static boolean hasClient() {
		return client != null;
	}

	static GameThread clientThread() {
		return client().thread();
	}

	private static ClientSide client() {
		ClientSide side = client;
		if (side == null) throw new Failure("client_required", "this needs a client and the run is a dedicated server");
		return side;
	}

	static JsonElement handle(Call call, Reply reply) throws Exception {
		if (stopping) throw new Failure("stopping", "the game is shutting down");
		return switch (call.tool) {
			case "mc_state" -> state(call);
			case "mc_tree" -> client().tree(call);
			case "mc_act" -> {
				ClientSide side = client();
				yield exclusively(MUTATION, call, () -> side.act(call));
			}
			case "mc_world" -> world(call);
			case "mc_wait" -> await(call);
			case "mc_screenshot" -> client().screenshot(call, reply);
			case "mc_reload" -> reload(call);
			default -> throw Failure.badRequest("unknown tool " + call.tool);
		};
	}

	public static <T> T exclusively(AtomicReference<Call> slot, Call call, Supplier<T> body) {
		if (!slot.compareAndSet(null, call)) {
			Call other = slot.get();
			throw new Failure("busy", "another " + (other == null ? "request" : other.tool + " request") + " is still running");
		}
		try {
			return body.get();
		} finally {
			slot.set(null);
		}
	}

	private static JsonElement state(Call call) {
		Args args = call.args;
		Target target = args.choice("target", Target.class, Target.SUMMARY);
		boolean onClient = args.choice("side", Side.class, Side.SERVER) == Side.CLIENT;
		String name = target.name().toLowerCase(java.util.Locale.ROOT);
		switch (target) {
			case SUMMARY -> args.only();
			case PLAYER -> args.only("side");
			case BLOCK -> args.only("pos", "dimension", "side");
			case INVENTORY -> args.only("pos", "dimension", "side");
			case ENTITY -> args.only("uuid");
			case EVENTS -> args.only("after", "limit");
			case TARGET, PERFORMANCE -> args.only();
			case ENVIRONMENT -> args.only("pos", "dimension");
			case REGION -> args.only("pos", "to", "dimension");
			case NEARBY -> args.only("radius", "limit");
			case NBT -> args.only("pos", "uuid", "dimension");
			case COMPONENTS -> args.only("slot", "revision", "side");
			case REGISTRY -> args.only("registry", "id", "namespace", "limit");
			case TAG -> args.only("registry", "id", "limit");
			case RECIPE, RESOURCE -> args.only("id");
		}
		if (onClient && args.has("dimension")) throw Failure.badRequest("the client only sees its current dimension");
		if (target == Target.TARGET || target == Target.RESOURCE || target == Target.COMPONENTS || onClient) return client().state(call, name);
		return switch (target) {
			case SUMMARY -> summary(call);
			case EVENTS -> {
				if (!World.loaded()) throw GameThread.notReady("server");
				yield Bridge.EVENTS.read("any", args.string("after", null), args.integer("limit", 1, 1000, 100));
			}
			case PERFORMANCE -> {
				JsonObject out = new JsonObject();
				out.add("server", World.THREAD.run(call, World::performance));
				if (client != null) out.add("client", client.performance(call));
				yield out;
			}
			default -> World.THREAD.run(call, () -> serverState(target, args));
		};
	}

	private static JsonElement serverState(Target target, Args args) {
		return switch (target) {
			case PLAYER -> Reads.player(World.player());
			case BLOCK -> Reads.block(World.level(args), args.pos("pos"));
			case INVENTORY -> args.has("pos") ? Reads.blockInventory(World.level(args), args.pos("pos")) : Reads.playerInventory(World.player());
			case ENTITY -> Reads.oneEntity(Reads.findEntity(World.server().getAllLevels(), args.string("uuid")));
			case ENVIRONMENT -> {
				BlockPos pos = args.has("pos") ? args.pos("pos") : World.player().blockPosition();
				yield Reads.environment(World.level(args), pos);
			}
			case REGION -> Reads.region(World.level(args), args.pos("pos"), args.pos("to"));
			case NEARBY -> Reads.nearby(World.player(), args.number("radius", 0, 256, 8), args.integer("limit", 1, 1000, 100));
			case NBT -> args.has("uuid")
					? Reads.entityNbt(Reads.findEntity(World.server().getAllLevels(), args.string("uuid")))
					: Reads.blockNbt(World.level(args), args.pos("pos"));
			case REGISTRY -> Reads.registry(World.level(args), args);
			case TAG -> Reads.tag(World.level(args), args);
			case RECIPE -> Reads.recipe(World.level(args), args.id("id"));
			default -> throw new IllegalStateException(target.name());
		};
	}

	private static JsonObject summary(Call call) {
		JsonObject out = new JsonObject();
		out.addProperty("minecraft", SharedConstants.getCurrentVersion().id());
		out.addProperty("run", Bridge.runDirectory().toString());
		out.addProperty("kind", FabricLoader.getInstance().getEnvironmentType().name().toLowerCase(java.util.Locale.ROOT));
		out.addProperty("world_loaded", World.loaded());
		if (World.loaded()) {
			out.add("server", World.THREAD.run(call, () -> {
				MinecraftServer server = World.server();
				JsonObject world = new JsonObject();
				world.addProperty("ready", World.ready());
				world.addProperty("session", Bridge.EVENTS.session());
				world.addProperty("tick", World.tick(server));
				world.addProperty("frozen", server.tickRateManager().isFrozen());
				world.addProperty("paused", server.isPaused());
				ServerPlayer player = World.playerOrNull();
				if (player != null) world.add("player", Reads.summary(player));
				return world;
			}));
		}
		if (client != null) out.add("client", client.summary(call));
		return out;
	}

	private static JsonElement world(Call call) {
		Args args = call.args;
		WorldAction action = args.choice("action", WorldAction.class, null);
		switch (action) {
			case COMMAND -> args.only("command");
			case TELEPORT -> args.only("to", "yaw", "pitch", "dimension");
			case SETBLOCK -> args.only("pos", "block", "dimension");
			case GIVE -> args.only("item", "count");
			case SAVE, STOP -> args.only();
		}
		if (action == WorldAction.STOP) return stop(call);
		return exclusively(MUTATION, call, () -> World.THREAD.run(call, () -> switch (action) {
			case COMMAND -> Commands.run(args.string("command"));
			case TELEPORT -> Commands.teleport(args);
			case SETBLOCK -> Commands.setBlock(args);
			case GIVE -> Commands.give(args);
			case SAVE -> save();
			case STOP -> throw new IllegalStateException();
		}));
	}

	private static JsonObject save() {
		MinecraftServer server = World.server();
		if (!server.saveEverything(true, true, true)) throw new Failure("save_failed", "Minecraft reported that saving failed");
		JsonObject out = new JsonObject();
		out.addProperty("saved", true);
		out.addProperty("tick", World.tick(server));
		return out;
	}

	/** Replies once the world is saved and closed. The process exits after that. */
	private static JsonObject stop(Call call) {
		if (World.loaded()) World.THREAD.run(call, Router::save);
		var stopped = World.whenStopped();
		boolean hadWorld = World.loaded();
		stopping = true;
		Shutdown.expectReply(call);
		MinecraftServer server = hadWorld ? World.THREAD.run(call, World::server) : null;
		if (client != null) {
			client.requestStop();
		} else if (server != null) {
			server.halt(false);
		} else {
			stopping = false;
			throw GameThread.notReady("server");
		}
		JsonObject out = new JsonObject();
		if (!hadWorld) {
			out.addProperty("saved", false);
			out.addProperty("reason", "no test world was loaded");
			return out;
		}
		try {
			if (!stopped.get(Math.max(0, call.remainingNanos()), TimeUnit.NANOSECONDS)) throw new Failure("save_failed", "the world closed without a confirmed save");
		} catch (TimeoutException e) {
			throw new Failure("timeout", "shutdown was requested but the world has not finished saving");
		} catch (InterruptedException e) {
			throw new Failure("cancelled", "the caller disconnected");
		} catch (ExecutionException e) {
			throw new IllegalStateException(e);
		}
		out.addProperty("saved", true);
		return out;
	}

	private static JsonElement await(Call call) {
		Args args = call.args;
		WaitFor condition = args.choice("for", WaitFor.class, null);
		switch (condition) {
			case READY, PAUSE, RESUME -> args.only();
			case SCREEN -> args.only("screen");
			case BLOCK -> args.only("pos", "block", "dimension");
			case EVENT -> args.only("event", "after");
			case STEP -> args.only("ticks");
			case TICK_RATE -> args.only("rate", "ticks");
		}
		return switch (condition) {
			case READY -> {
				if (client != null) client.awaitReady(call);
				else World.awaitServerReady(call);
				yield summary(call);
			}
			case SCREEN -> client().awaitScreen(call);
			case BLOCK -> Commands.awaitBlock(call);
			case EVENT -> awaitEvent(call);
			case PAUSE -> Clock.pause(call);
			case STEP -> Clock.step(call);
			case RESUME -> Clock.resume(call);
			case TICK_RATE -> Clock.fastForward(call);
		};
	}

	private static JsonObject awaitEvent(Call call) {
		if (!World.loaded()) throw GameThread.notReady("server");
		String kind = call.args.string("event", "any");
		// Without a cursor only events from now on count.
		String after = call.args.string("after", Bridge.EVENTS.cursor());
		return World.THREAD.await(call, () -> "no " + kind + " event happened", () -> {
			JsonObject found = Bridge.EVENTS.read(kind, after, 100);
			return found.getAsJsonArray("events").isEmpty() ? null : found;
		});
	}

	private static JsonElement reload(Call call) {
		Args args = call.args;
		ReloadAction action = args.choice("action", ReloadAction.class, null);
		switch (action) {
			case ASSETS, DATA, TWEAK_RESET -> args.only("id");
			case TWEAK_LIST -> args.only();
			case TWEAK_SET -> args.only("id", "value");
		}
		return exclusively(MUTATION, call, () -> switch (action) {
			case ASSETS -> client().reloadAssets(call);
			case DATA -> DataReload.reload(call);
			case TWEAK_LIST -> Tweaks.list(call);
			case TWEAK_SET -> Tweaks.set(call);
			case TWEAK_RESET -> Tweaks.reset(call);
		});
	}
}
