package dev.mcdev;

import java.util.List;
import java.util.Optional;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.entity.BlockEntity;
//? if >=1.21.11 {
import net.minecraft.util.Util;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.TagValueOutput;
//?} else {
/*import net.minecraft.Util;
import net.minecraft.world.level.GameRules;
*///?}
//? if >=1.20.5
import net.minecraft.server.ServerTickRateManager;

/** What Minecraft's own code calls differently from one supported version to the next. */
public final class Mc {
	private Mc() {
	}

	public static String version() {
		//? if >=1.21.11 {
		return SharedConstants.getCurrentVersion().id();
		//?} else
		/*return SharedConstants.getCurrentVersion().getId();*/
	}

	// Registries.

	public static Identifier id(ResourceKey<?> key) {
		//? if >=1.21.11 {
		return key.identifier();
		//?} else
		/*return key.location();*/
	}

	public static DynamicOps<JsonElement> ops(RegistryAccess registries) {
		//? if >=1.20.5 {
		return registries.createSerializationContext(JsonOps.INSTANCE);
		//?} else
		/*return net.minecraft.resources.RegistryOps.create(JsonOps.INSTANCE, registries);*/
	}

	static <T> Optional<Registry<T>> registry(RegistryAccess registries, ResourceKey<Registry<T>> key) {
		//? if >=1.21.11 {
		return registries.lookup(key);
		//?} else
		/*return registries.registry(key);*/
	}

	static <T> Optional<Holder.Reference<T>> holder(Registry<T> registry, Identifier id) {
		//? if >=1.21.11 {
		return registry.get(id);
		//?} else
		/*return registry.getHolder(ResourceKey.create(registry.key(), id));*/
	}

	static <T> Optional<HolderSet.Named<T>> tag(Registry<T> registry, Identifier id) {
		TagKey<T> key = TagKey.create(registry.key(), id);
		//? if >=1.21.11 {
		return registry.get(key);
		//?} else
		/*return registry.getTag(key);*/
	}

	// Data.

	public static CompoundTag nbt(Entity entity) {
		//? if >=1.21.11 {
		TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, entity.registryAccess());
		entity.saveWithoutId(output);
		return output.buildResult();
		//?} else
		/*return entity.saveWithoutId(new CompoundTag());*/
	}

	static CompoundTag nbt(BlockEntity entity, RegistryAccess registries) {
		//? if >=1.20.5 {
		return entity.saveWithFullMetadata(registries);
		//?} else
		/*return entity.saveWithFullMetadata();*/
	}

	/** The item a stack was made of, even once it is used up and claims to be air. */
	static String originalItem(ItemStack stack) {
		//? if >=26.1 {
		return stack.item == null ? null : BuiltInRegistries.ITEM.getKey(stack.item.value()).toString();
		//?} else
		/*return stack.item == null ? null : BuiltInRegistries.ITEM.getKey(stack.item).toString();*/
	}

	/** Null when there is no such recipe. */
	static JsonElement recipe(ServerLevel level, Identifier id) {
		var recipes = level.getServer().getRecipeManager();
		//? if >=1.21.11 {
		return recipes.byKey(ResourceKey.create(Registries.RECIPE, id)).map(holder -> encode(level.registryAccess(), holder.value())).orElse(null);
		//?} else if >=1.20.5 {
		/*return recipes.byKey(id).map(holder -> encode(level.registryAccess(), holder.value())).orElse(null);
		*///?} else
		/*return recipes.byKey(id).map(recipe -> encode(level.registryAccess(), recipe)).orElse(null);*/
	}

	static JsonElement encode(RegistryAccess registries, Recipe<?> recipe) {
		//? if >=26.4 {
		return Recipe.DIRECT_CODEC.encodeStart(ops(registries), recipe).getOrThrow(message -> new Failure("unavailable", "this recipe cannot be written as JSON: " + message));
		//?} else if >=1.20.5 {
		/*return Recipe.CODEC.encodeStart(ops(registries), recipe).getOrThrow(message -> new Failure("unavailable", "this recipe cannot be written as JSON: " + message));
		*///?} else {
		/*// Recipes can only be read here, not written, so say what this one makes and from what.
		JsonObject out = new JsonObject();
		out.addProperty("type", BuiltInRegistries.RECIPE_SERIALIZER.getKey(recipe.getSerializer()).toString());
		com.google.gson.JsonArray ingredients = new com.google.gson.JsonArray();
		recipe.getIngredients().forEach(ingredient -> ingredients.add(ingredient.toJson()));
		out.add("ingredients", ingredients);
		out.add("result", Reads.item(registries, recipe.getResultItem(registries)));
		if (recipe instanceof net.minecraft.world.item.crafting.AbstractCookingRecipe cooking) {
			out.addProperty("cookingtime", cooking.getCookingTime());
			out.addProperty("experience", cooking.getExperience());
		}
		if (recipe instanceof net.minecraft.world.item.crafting.ShapedRecipe shaped) {
			out.addProperty("width", shaped.getWidth());
			out.addProperty("height", shaped.getHeight());
		}
		return out;
		*///?}
	}

	/** Reads a recipe file as the game would. Throws a Failure when it is not valid. */
	static JsonElement normalise(MinecraftServer server, Identifier id, JsonElement json) {
		//? if >=26.4 {
		Recipe<?> parsed = Recipe.DIRECT_CODEC.parse(ops(server.registryAccess()), json).getOrThrow(message -> invalid(id, message));
		//?} else if >=1.20.5 {
		/*Recipe<?> parsed = Recipe.CODEC.parse(ops(server.registryAccess()), json).getOrThrow(message -> invalid(id, message));
		*///?} else {
		/*Recipe<?> parsed;
		try {
			parsed = net.minecraft.world.item.crafting.RecipeManager.fromJson(id, json.getAsJsonObject());
		} catch (com.google.gson.JsonParseException | IllegalStateException | IllegalArgumentException | net.minecraft.ResourceLocationException e) {
			throw invalid(id, e.getMessage());
		}
		*///?}
		return encode(server.registryAccess(), parsed);
	}

	private static Failure invalid(Identifier id, String message) {
		return new Failure("invalid_resource", id + " is not a valid recipe, nothing was changed: " + message);
	}

	/** Folder names of data files were plural until 1.21. */
	static String folder(String current) {
		//? if >=1.21 {
		return current;
		//?} else
		/*return current.equals("tags") ? current : current + "s";*/
	}

	// Players.

	public static int selectedSlot(Player player) {
		//? if >=1.21.11 {
		return player.getInventory().getSelectedSlot();
		//?} else
		/*return player.getInventory().selected;*/
	}

	/** Null when the client does not know it yet. */
	static GameType gameMode(Player player) {
		//? if >=1.21.11 {
		return player.gameMode();
		//?} else {
		/*if (player instanceof ServerPlayer known) return known.gameMode.getGameModeForPlayer();
		return Router.clientGameMode(player);
		*///?}
	}

	/** Fails if Minecraft cannot read this command. */
	static void requireValid(MinecraftServer server, String command) {
		CommandSourceStack source = owner(server.createCommandSourceStack(), (success, result) -> {
		});
		String text = command.startsWith("/") ? command.substring(1) : command;
		try {
			//? if >=26.4 {
			server.getCommands().parseBox().parse(text, net.minecraft.commands.ParseContext.of(source)).unpack();
			//?} else {
			/*var wrong = net.minecraft.commands.Commands.getParseException(server.getCommands().getDispatcher().parse(text, source));
			if (wrong != null) throw wrong;
			*///?}
		} catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
			throw new Failure("command_failed", e.getMessage());
		}
	}

	static CommandSourceStack owner(CommandSourceStack source, java.util.function.BiConsumer<Boolean, Integer> result) {
		//? if >=1.21.11 {
		return source.withPermission(LevelBasedPermissionSet.OWNER).withCallback(result::accept);
		//?} else if >=1.20.5 {
		/*return source.withPermission(4).withCallback(result::accept);
		*///?} else
		/*return source.withPermission(4).withCallback((context, success, value) -> result.accept(success, value));*/
	}

	// The world.

	static void holdStill(MinecraftServer server) {
		var rules = server.overworld().getGameRules();
		//? if >=1.21.11 {
		rules.set(GameRules.SPAWN_MOBS, false, server);
		rules.set(GameRules.ADVANCE_TIME, false, server);
		rules.set(GameRules.ADVANCE_WEATHER, false, server);
		//?} else {
		/*rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
		rules.getRule(GameRules.RULE_DAYLIGHT).set(false, server);
		rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, server);
		*///?}
	}

	/** Loot has random sequences of its own, kept with the world. */
	static void seedLoot(ServerLevel level, int seed) {
		//? if >=26.1 {
		var sequences = level.getServer().getRandomSequences();
		//?} else
		/*var sequences = level.getRandomSequences();*/
		//? if >=1.20.5 {
		sequences.clear();
		sequences.setSeedDefaults(seed, true, true);
		//?} else {
		/*sequences.sequences.clear();
		sequences.seed = seed;
		*///?}
	}

	/** Generators that outlive what uses them, besides those of levels and entities. */
	static List<RandomSource> sharedRandoms(MinecraftServer server) {
		//? if >=26.1 {
		return List.of(server.random);
		//?} else
		/*return List.of(server.random, net.minecraft.world.entity.ai.sensing.Sensor.RANDOM);*/
	}

	/** What decides which of its files a sound uses. */
	public static RandomSource soundRandom(net.minecraft.world.level.Level level) {
		//? if >=26.1 {
		return level.soundSeedGenerator;
		//?} else
		/*return level.threadSafeRandom;*/
	}

	/** The number of the newest entity. */
	static java.util.concurrent.atomic.AtomicInteger entityCounter() {
		//? if >=26.1 {
		return ServerLevel.ENTITY_COUNTER;
		//?} else
		/*return Entity.ENTITY_COUNTER;*/
	}

	static String precipitation(ServerLevel level, BlockPos pos) {
		//? if >=1.21.11 {
		return level.precipitationAt(pos).getSerializedName();
		//?} else {
		/*if (!level.isRaining() || !level.canSeeSky(pos)) return "none";
		return level.getBiome(pos).value().getPrecipitationAt(pos).name().toLowerCase(java.util.Locale.ROOT);
		*///?}
	}

	// Ticks.

	//? if >=1.20.5 {
	static ServerTickRateManager ticks(MinecraftServer server) {
		return server.tickRateManager();
	}
	//?} else {
	/*static Ticks ticks(MinecraftServer server) {
		return Ticks.ACTIVE;
	}
	*///?}

	static boolean paused(MinecraftServer server) {
		//? if >=1.20.5 {
		return server.isPaused();
		//?} else
		/*return Router.clientPaused();*/
	}

	/** When the next tick is due, on the game's clock. */
	static long nextTickNanos(MinecraftServer server) {
		//? if >=1.20.5 {
		return server.nextTickTimeNanos;
		//?} else
		/*return server.nextTickTime * 1_000_000;*/
	}

	/** Makes the next tick due one tick after this moment on the game's clock. */
	public static void startTick(MinecraftServer server, long now) {
		long due = now + (long) (1_000_000_000 / ticks(server).tickrate());
		//? if >=1.20.5 {
		server.nextTickTimeNanos = due;
		//?} else
		/*server.nextTickTime = due / 1_000_000;*/
	}

	/** The time the game reads. The client sets its own source while it starts. */
	static java.util.function.LongSupplier clock() {
		return Util.timeSource;
	}

	static void clock(java.util.function.LongSupplier nanos) {
		Util.timeSource = nanos::getAsLong;
	}

	static ProfilerFiller tee(ProfilerFiller one, ProfilerFiller other) {
		//? if >=1.21.11 {
		return new net.minecraft.util.profiling.ProfilerFiller.CombinedProfileFiller(one, other);
		//?} else
		/*return ProfilerFiller.tee(one, other);*/
	}

	static double averageTickMs(MinecraftServer server) {
		//? if >=1.20.5 {
		return server.getAverageTickTimeNanos() / 1e6;
		//?} else
		/*return server.getAverageTickTime();*/
	}
}
