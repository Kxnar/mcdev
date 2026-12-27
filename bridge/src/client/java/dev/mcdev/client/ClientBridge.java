package dev.mcdev.client;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcdev.Bridge;
import dev.mcdev.Call;
import dev.mcdev.ClientSide;
import dev.mcdev.Failure;
import dev.mcdev.GameClock;
import dev.mcdev.GameThread;
import dev.mcdev.Mc;
import dev.mcdev.Randomness;
import dev.mcdev.Reads;
import dev.mcdev.Reply;
import dev.mcdev.Router;
import dev.mcdev.Terrain;
import dev.mcdev.Tweaks;
import dev.mcdev.World;
import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.flat.FlatLayerInfo;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/** The client half: opens the test world and answers requests about the player, screens and frames. */
public final class ClientBridge implements ClientModInitializer, ClientSide {
	private static final int READY_CHUNK_RADIUS = 2;
	private static final int READY_FRAMES = 10;
	/** How long a screen with buttons may stay up during startup before it counts as a question. */
	private static final long QUESTION_NANOS = TimeUnit.SECONDS.toNanos(3);

	/** Whether this run draws without any display server. */
	public static final boolean HEADLESS = Bridge.ACTIVE && Boolean.getBoolean("mcdev.headless");
	/** Whether this run keeps its window off the desktop. */
	public static final boolean HIDDEN = Bridge.ACTIVE && Boolean.getBoolean("mcdev.hidden");

	static final GameThread TICK = new GameThread("client", Minecraft::getInstance);
	static final GameThread FRAME = new GameThread("render", Minecraft::getInstance);

	/** How often everything that moves by itself was put back to its start. Client thread only. */
	public static int restarts;

	/** Client thread only. */
	private static boolean started, opened;

	@Override
	public void onInitializeClient() {
		if (!Bridge.ACTIVE) return;
		Router.setClient(this);
		Bridge.listen();
	}

	// Hooks, called by mixins on the client thread.

	public static void endTick() {
		if (!Bridge.ACTIVE) return;
		if (!started) GameClock.install();
		started = true;
		Minecraft minecraft = Minecraft.getInstance();
		if (!opened && ClientMc.overlay() == null && ClientMc.screen() instanceof TitleScreen) {
			opened = true;
			ClientMc.schedule(ClientMc::openWorld);
		}
		if (opened && minecraft.level == null && ClientMc.overlay() == null) ClientMc.answerExperimental(ClientMc.screen());
		View.tick();
		TICK.boundary();
	}

	public static void endFrame() {
		if (!Bridge.ACTIVE || RenderOnDemand.skipped()) return;
		Randomness.drawing(false);
		Screens.endFrame();
		Frames.completed();
		FRAME.boundary();
	}

	public static void leaving() {
		Minecraft minecraft = Minecraft.getInstance();
		// The game also takes this path from the title screen, on its way into a world.
		if (!Bridge.ACTIVE || minecraft.level == null && minecraft.getSingleplayerServer() == null) return;
		Input.releaseAll();
		View.reset();
		Tweaks.restoreAll(true);
		Failure closed = new Failure("world_closed", "the client left the test world");
		TICK.failAll(closed);
		FRAME.failAll(closed);
	}

	// The world.

	/** Unless the run asked for normal terrain: bedrock at the bottom and grass at Y=64. dev.gradle writes the same layers for a dedicated server. */
	//? if >=1.21.11 {
	static WorldDimensions flat(HolderLookup.Provider registries) {
	//?} else
	/*static WorldDimensions flat(net.minecraft.core.RegistryAccess registries) {*/
		if (Terrain.ofRun().normal()) return WorldPresets.createNormalWorldDimensions(registries);
		FlatLevelGeneratorSettings defaults = FlatLevelGeneratorSettings.getDefault(
				registries.lookupOrThrow(Registries.BIOME), registries.lookupOrThrow(Registries.STRUCTURE_SET), registries.lookupOrThrow(Registries.PLACED_FEATURE));
		FlatLevelGeneratorSettings layers = defaults.withBiomeAndLayers(List.of(
				new FlatLayerInfo(1, Blocks.BEDROCK), new FlatLayerInfo(125, Blocks.STONE), new FlatLayerInfo(2, Blocks.DIRT), new FlatLayerInfo(1, Blocks.GRASS_BLOCK)),
				Optional.empty(), registries.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS));
		return WorldPresets.createNormalWorldDimensions(registries).replaceOverworldGenerator(registries, new FlatLevelSource(layers));
	}

	/** Null once the player can act and the surroundings can be drawn. */
	private static String missing() {
		Minecraft minecraft = Minecraft.getInstance();
		if (ClientMc.overlay() != null) return "resources are still loading";
		Screen screen = ClientMc.screen();
		if (minecraft.level == null || minecraft.player == null || ClientMc.loadsTerrain(screen)) {
			return "the world is not open" + (screen == null ? "" : ", the current screen is " + Screens.describe(screen).get("class").getAsString() + " \"" + screen.getTitle().getString() + "\"");
		}
		if (!World.ready()) return "the server is still starting";
		BlockPos feet = minecraft.player.blockPosition();
		for (int x = -READY_CHUNK_RADIUS; x <= READY_CHUNK_RADIUS; x++) {
			for (int z = -READY_CHUNK_RADIUS; z <= READY_CHUNK_RADIUS; z++) {
				if (!Reads.isLoaded(minecraft.level, feet.offset(x * 16, 0, z * 16))) return "chunks are still loading";
			}
		}
		return null;
	}

	/** Whether the game gave up opening the test world. It says why only in its log. */
	private static boolean worldFailed() {
		Screen screen = ClientMc.screen();
		return screen instanceof TitleScreen && !World.entered() || ClientMc.offersRepair(screen);
	}

	/** The world a request may act on. Call it on the client thread. */
	static Minecraft inWorld() {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.level == null || minecraft.player == null) throw GameThread.notReady("the player");
		if (!World.loaded()) throw new Failure("not_test_world", "the game is not in the test world this run owns");
		return minecraft;
	}

	@Override
	public GameThread thread() {
		return TICK;
	}

	@Override
	public void awaitReady(Call call) {
		// Login passes through ticks that look ready before the loading screen opens, so it has to stay ready
		// while the terrain around the camera, which is meshed in the background, gets drawn.
		String[] missing = {"the client is still starting"};
		int[] frames = {0};
		long[] asked = {-1, 0};
		FRAME.await(call, () -> missing[0], () -> {
			missing[0] = missing();
			if (missing[0] != null) {
				frames[0] = 0;
				if (!Screens.hasButtons()) {
					asked[0] = -1;
				} else if (asked[0] != Screens.revision()) {
					asked[0] = Screens.revision();
					asked[1] = System.nanoTime();
				} else if (System.nanoTime() - asked[1] > QUESTION_NANOS) {
					if (opened && worldFailed()) {
						// The CLI adds what the log says.
						JsonObject detail = new JsonObject();
						detail.add("screen", Screens.describe(ClientMc.screen()));
						throw new Failure("world_failed", "the test world did not load", detail);
					}
					throw new Failure("screen_waiting", missing[0] + " and it waits for a choice. Read tree and click one", Screens.describe(ClientMc.screen()));
				}
				return null;
			}
			missing[0] = "the terrain is still being drawn";
			frames[0]++;
			return frames[0] > READY_FRAMES && ClientMc.terrainDrawn() || frames[0] > 600 ? Boolean.TRUE : null;
		});
	}

	@Override
	public void reset(Call call) {
		CompletableFuture<Void> done = new CompletableFuture<>();
		World.forget();
		// Closing the world drops tasks that wait their turn, and ends requests that wait for it. This one waits beside them.
		ClientMc.schedule(() -> {
			try {
				ClientMc.leaveWorld();
				ClientMc.deleteWorld();
				ClientMc.openWorld();
				done.complete(null);
			} catch (Exception | LinkageError e) {
				done.completeExceptionally(e);
			}
		});
		try {
			done.get(Math.max(0, call.remainingNanos()), TimeUnit.NANOSECONDS);
		} catch (InterruptedException e) {
			throw new Failure("cancelled", "the caller disconnected");
		} catch (TimeoutException e) {
			throw new Failure("timeout", "the test world is still being replaced. It goes on, use wait ready");
		} catch (ExecutionException e) {
			throw new Failure("reset_failed", "the test world could not be replaced: " + e.getCause());
		}
		this.awaitReady(call);
	}

	private static final int ARRIVED = 1, HOPELESS = 0, NOT_HERE = -1;

	/** Whether what surrounds the player arrived and was drawn before most of the time ran out. */
	@Override
	public boolean arrived(Call call) {
		long spare = Math.min(1_000_000_000L, call.remainingNanos() / 4);
		int outcome;
		do {
			// Until it is here there is nothing new to draw.
			if (RenderOnDemand.enabled()) TICK.await(call, () -> "chunks are still loading", () -> missing() == null || call.remainingNanos() < spare || Minecraft.getInstance().isPaused() ? Boolean.TRUE : null);
			int[] frames = {0};
			outcome = FRAME.await(call, () -> "no frame was drawn", () -> {
				String missing = missing();
				frames[0] = missing == null && ClientMc.terrainDrawn() ? frames[0] + 1 : 0;
				if (frames[0] >= 3) return ARRIVED;
				// Behind a menu that pauses the game nothing arrives.
				if (call.remainingNanos() < spare || frames[0] == 0 && Minecraft.getInstance().isPaused()) return HOPELESS;
				return missing != null && RenderOnDemand.enabled() ? NOT_HERE : null;
			});
		} while (outcome == NOT_HERE);
		return outcome == ARRIVED;
	}

	@Override
	public JsonElement command(Call call, String command) {
		return Actions.command(call, command);
	}

	@Override
	public JsonObject summary(Call call) {
		return TICK.run(call, () -> {
			Minecraft minecraft = Minecraft.getInstance();
			String missing = missing();
			JsonObject out = new JsonObject();
			out.addProperty("ready", missing == null);
			if (missing != null) out.addProperty("waiting_for", missing);
			out.add("screen", Screens.describe(ClientMc.screen()));
			out.addProperty("revision", Screens.revision());
			out.addProperty("frame", Frames.count());
			if (RenderOnDemand.enabled()) out.addProperty("rendering", "on_demand");
			out.addProperty("framebuffer_width", minecraft.getWindow().getWidth());
			out.addProperty("framebuffer_height", minecraft.getWindow().getHeight());
			return out;
		});
	}

	@Override
	public JsonElement state(Call call, String target) {
		return Observe.read(call, target);
	}

	@Override
	public JsonElement tree(Call call) {
		return Screens.tree(call);
	}

	@Override
	public JsonElement awaitScreen(Call call) {
		return Screens.await(call);
	}

	@Override
	public JsonElement awaitFrames(Call call) {
		return Frames.await(call);
	}

	@Override
	public void warmUp(Call call) {
		RenderOnDemand.hold(call).close();
	}

	@Override
	public JsonElement act(Call call) {
		return Actions.act(call);
	}

	@Override
	public JsonElement screenshot(Call call, Reply reply) throws Exception {
		return Frames.handle(call, reply);
	}

	@Override
	public JsonElement reloadAssets(Call call) {
		return AssetReload.reload(call);
	}

	@Override
	public JsonObject performance(Call call) {
		if (RenderOnDemand.enabled()) {
			JsonObject out = Frames.sample(call);
			out.addProperty("framerate_limit", ClientBridge.TICK.run(call, ClientMc::framerateLimit));
			return out;
		}
		return TICK.run(call, () -> {
			Minecraft minecraft = Minecraft.getInstance();
			JsonObject out = new JsonObject();
			out.addProperty("fps", minecraft.getFps());
			out.addProperty("fps_window_ms", 1000);
			out.addProperty("framerate_limit", ClientMc.framerateLimit());
			Frames.timing(1200).entrySet().forEach(entry -> out.add(entry.getKey(), entry.getValue()));
			return out;
		});
	}

	@Override
	public void seed(Call call, int seed) {
		TICK.run(call, () -> {
			Minecraft minecraft = inWorld();
			// Before the sequence starts: a class loaded for the first time may draw from it.
			var shared = ClientMc.sharedRandoms();
			Randomness.seedClient(seed);
			minecraft.level.getRandom().setSeed(Randomness.next());
			minecraft.level.randValue = (int) Randomness.next();
			Mc.soundRandom(minecraft.level).setSeed(Randomness.next());
			shared.forEach(random -> random.setSeed(Randomness.next()));
			// Those in the air came from another sequence.
			minecraft.particleEngine.clearParticles();
			ClientMc.steadyLight();
			restarts++;
			return Randomness.entities(minecraft.level.entitiesForRendering());
		});
	}

	@Override
	public boolean paused() {
		return Minecraft.getInstance().isPaused();
	}

	@Override
	public GameType gameMode(Player player) {
		return player == Minecraft.getInstance().player ? ClientMc.gameMode() : null;
	}

	@Override
	public void requestStop() {
		Minecraft minecraft = Minecraft.getInstance();
		minecraft.execute(minecraft::stop);
	}
}
