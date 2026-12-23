package dev.mcdev;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.TypedDataComponent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Turns live game objects into JSON. Everything here runs on the thread that owns the object. */
public final class Reads {
	private static final int REGION_LIMIT = 4096;

	private Reads() {
	}

	public static boolean isLoaded(Level level, BlockPos pos) {
		return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
	}

	public static DynamicOps<JsonElement> ops(RegistryAccess registries) {
		return registries.createSerializationContext(JsonOps.INSTANCE);
	}

	public static JsonArray pos(BlockPos pos) {
		JsonArray out = new JsonArray();
		out.add(pos.getX());
		out.add(pos.getY());
		out.add(pos.getZ());
		return out;
	}

	public static JsonArray vec(Vec3 vec) {
		JsonArray out = new JsonArray();
		out.add(World.round(vec.x));
		out.add(World.round(vec.y));
		out.add(World.round(vec.z));
		return out;
	}

	/** Marks which side and tick an observation belongs to. */
	public static JsonObject observed(Level level) {
		JsonObject out = new JsonObject();
		out.addProperty("side", level.isClientSide() ? "client" : "server");
		out.addProperty("tick", level.getGameTime());
		out.addProperty("dimension", level.dimension().identifier().toString());
		return out;
	}

	public static JsonObject block(Level level, BlockPos pos) {
		World.requireLoaded(level, pos);
		BlockState state = level.getBlockState(pos);
		JsonObject out = observed(level);
		out.add("pos", pos(pos));
		out.addProperty("id", BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
		out.addProperty("state", BlockStateParser.serialize(state));
		BlockEntity entity = level.getBlockEntity(pos);
		if (entity != null) out.addProperty("block_entity", BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType()).toString());
		return out;
	}

	public static JsonElement item(RegistryAccess registries, ItemStack stack) {
		if (stack.isEmpty()) return com.google.gson.JsonNull.INSTANCE;
		return ItemStack.CODEC.encodeStart(ops(registries), stack).result().orElseGet(() -> {
			JsonObject out = new JsonObject();
			out.addProperty("id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
			out.addProperty("count", stack.getCount());
			out.addProperty("components", "unavailable");
			return out;
		});
	}

	private static JsonArray items(RegistryAccess registries, Container container) {
		JsonArray out = new JsonArray();
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			ItemStack stack = container.getItem(slot);
			if (stack.isEmpty()) continue;
			JsonObject entry = new JsonObject();
			entry.addProperty("slot", slot);
			entry.add("item", item(registries, stack));
			out.add(entry);
		}
		return out;
	}

	public static JsonObject blockInventory(Level level, BlockPos pos) {
		World.requireLoaded(level, pos);
		Container container = HopperBlockEntity.getContainerAt(level, pos);
		if (container == null) throw new Failure("not_found", "no vanilla-style inventory at " + pos.toShortString() + ", try nbt");
		JsonObject out = observed(level);
		out.add("pos", pos(pos));
		out.addProperty("size", container.getContainerSize());
		out.add("items", items(level.registryAccess(), container));
		return out;
	}

	public static JsonObject playerInventory(Player player) {
		JsonObject out = observed(player.level());
		out.addProperty("selected_slot", player.getInventory().getSelectedSlot());
		out.addProperty("size", player.getInventory().getContainerSize());
		out.add("items", items(player.registryAccess(), player.getInventory()));
		return out;
	}

	public static JsonObject entity(Entity entity) {
		JsonObject out = new JsonObject();
		out.addProperty("uuid", entity.getStringUUID());
		out.addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
		out.addProperty("name", entity.getName().getString());
		out.add("pos", vec(entity.position()));
		out.addProperty("yaw", World.round(entity.getYRot()));
		out.addProperty("pitch", World.round(entity.getXRot()));
		out.add("velocity", vec(entity.getDeltaMovement()));
		out.addProperty("on_ground", entity.onGround());
		if (entity.getVehicle() != null) out.addProperty("vehicle", entity.getVehicle().getStringUUID());
		if (entity instanceof LivingEntity living) {
			out.addProperty("health", living.getHealth());
			out.addProperty("max_health", living.getMaxHealth());
		}
		if (entity instanceof ItemEntity item) out.add("item", item(entity.registryAccess(), item.getItem()));
		return out;
	}

	private static JsonObject merge(JsonObject into, JsonObject from) {
		from.entrySet().forEach(entry -> into.add(entry.getKey(), entry.getValue()));
		return into;
	}

	public static JsonObject oneEntity(Entity entity) {
		return merge(observed(entity.level()), entity(entity));
	}

	public static JsonObject player(Player player) {
		JsonObject out = oneEntity(player);
		out.add("block_pos", pos(player.blockPosition()));
		out.addProperty("food", player.getFoodData().getFoodLevel());
		out.addProperty("experience_level", player.experienceLevel);
		out.addProperty("sneaking", player.isShiftKeyDown());
		out.addProperty("sprinting", player.isSprinting());
		if (player.gameMode() != null) out.addProperty("game_mode", player.gameMode().getSerializedName());
		out.addProperty("selected_slot", player.getInventory().getSelectedSlot());
		out.add("main_hand", item(player.registryAccess(), player.getMainHandItem()));
		out.add("off_hand", item(player.registryAccess(), player.getOffhandItem()));
		return out;
	}

	/** Only entities that are already loaded. */
	public static Entity findEntity(Iterable<ServerLevel> levels, String text) {
		UUID uuid = parseUuid(text);
		for (ServerLevel level : levels) {
			Entity entity = level.getEntity(uuid);
			if (entity != null) return entity;
		}
		throw new Failure("not_found", "no loaded entity " + text);
	}

	public static UUID parseUuid(String text) {
		try {
			return UUID.fromString(text);
		} catch (IllegalArgumentException e) {
			throw Failure.badRequest("not a UUID: " + text);
		}
	}

	public static JsonObject nearby(Player player, double radius, int limit) {
		Level level = player.level();
		List<Entity> found = new ArrayList<>(level.getEntities(player, new AABB(player.position(), player.position()).inflate(radius), e -> e.distanceTo(player) <= radius));
		found.sort(Comparator.comparingDouble(player::distanceTo));
		JsonObject out = observed(level);
		out.addProperty("count", found.size());
		JsonArray entities = new JsonArray();
		for (Entity entity : found.subList(0, Math.min(limit, found.size()))) {
			JsonObject json = entity(entity);
			json.addProperty("distance", World.round(entity.distanceTo(player)));
			entities.add(json);
		}
		out.add("entities", entities);
		return out;
	}

	public static JsonObject environment(ServerLevel level, BlockPos pos) {
		World.requireLoaded(level, pos);
		LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
		JsonObject out = observed(level);
		out.add("pos", pos(pos));
		out.addProperty("biome", level.getBiome(pos).unwrapKey().map(key -> key.identifier().toString()).orElse("unregistered"));
		out.addProperty("block_light", level.getBrightness(LightLayer.BLOCK, pos));
		out.addProperty("sky_light", level.getBrightness(LightLayer.SKY, pos));
		out.addProperty("sees_sky", level.canSeeSky(pos));
		out.addProperty("raining", level.isRaining());
		out.addProperty("thundering", level.isThundering());
		out.addProperty("precipitation_here", level.precipitationAt(pos).getSerializedName());
		out.addProperty("redstone_power", level.getBestNeighborSignal(pos));
		out.addProperty("chunk", chunk.getFullStatus().name().toLowerCase(Locale.ROOT));
		return out;
	}

	public static JsonObject region(ServerLevel level, BlockPos a, BlockPos b) {
		BlockPos from = BlockPos.min(a, b), to = BlockPos.max(a, b);
		long volume = (to.getX() - from.getX() + 1L) * (to.getY() - from.getY() + 1L) * (to.getZ() - from.getZ() + 1L);
		if (volume > REGION_LIMIT) throw Failure.badRequest("region has " + volume + " blocks, the limit is " + REGION_LIMIT);
		Map<BlockState, Integer> palette = new LinkedHashMap<>();
		JsonArray blocks = new JsonArray();
		JsonArray blockEntities = new JsonArray();
		int unloaded = 0;
		for (int y = from.getY(); y <= to.getY(); y++) {
			for (int z = from.getZ(); z <= to.getZ(); z++) {
				for (int x = from.getX(); x <= to.getX(); x++) {
					BlockPos pos = new BlockPos(x, y, z);
					if (!level.isInWorldBounds(pos) || !isLoaded(level, pos)) {
						blocks.add(-1);
						unloaded++;
						continue;
					}
					blocks.add(palette.computeIfAbsent(level.getBlockState(pos), state -> palette.size()));
					BlockEntity entity = level.getBlockEntity(pos);
					if (entity != null) {
						JsonObject json = new JsonObject();
						json.add("pos", pos(pos));
						json.addProperty("type", BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType()).toString());
						blockEntities.add(json);
					}
				}
			}
		}
		JsonArray names = new JsonArray();
		palette.keySet().forEach(state -> names.add(BlockStateParser.serialize(state)));
		JsonObject out = observed(level);
		out.add("from", pos(from));
		out.add("to", pos(to));
		out.addProperty("order", "x fastest, then z, then y");
		out.add("palette", names);
		out.add("blocks", blocks);
		out.addProperty("unloaded", unloaded);
		out.add("block_entities", blockEntities);
		return out;
	}

	public static JsonObject blockNbt(ServerLevel level, BlockPos pos) {
		World.requireLoaded(level, pos);
		BlockEntity entity = level.getBlockEntity(pos);
		if (entity == null) throw new Failure("not_found", "no block entity at " + pos.toShortString());
		JsonObject out = observed(level);
		out.add("pos", pos(pos));
		out.addProperty("nbt", entity.saveWithFullMetadata(level.registryAccess()).toString());
		return out;
	}

	public static JsonObject entityNbt(Entity entity) {
		TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, entity.registryAccess());
		entity.saveWithoutId(output);
		CompoundTag tag = output.buildResult();
		JsonObject out = observed(entity.level());
		out.addProperty("uuid", entity.getStringUUID());
		out.addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
		out.addProperty("nbt", tag.toString());
		return out;
	}

	/** Every effective component, including the defaults of the item type. */
	public static JsonObject components(Level level, ItemStack stack) {
		JsonObject out = observed(level);
		out.add("item", stack.isEmpty() ? com.google.gson.JsonNull.INSTANCE : new JsonPrimitive(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString()));
		out.addProperty("count", stack.getCount());
		JsonObject components = new JsonObject();
		JsonArray unavailable = new JsonArray();
		DynamicOps<JsonElement> ops = ops(level.registryAccess());
		for (TypedDataComponent<?> component : stack.getComponents()) {
			String id = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(component.type()).toString();
			component.encodeValue(ops).result().ifPresentOrElse(value -> components.add(id, value), () -> unavailable.add(id));
		}
		out.add("components", components);
		if (!unavailable.isEmpty()) out.add("unavailable", unavailable);
		return out;
	}

	private static Registry<?> findRegistry(RegistryAccess registries, String name) {
		ResourceKey<Registry<Object>> key = ResourceKey.createRegistryKey(Args.parseId("registry", name));
		return registries.lookup(key).orElseThrow(() -> new Failure("not_found", "no registry " + name));
	}

	public static JsonObject registry(ServerLevel level, Args args) {
		return registry(level, findRegistry(level.registryAccess(), args.string("registry")), args);
	}

	private static <T> JsonObject registry(ServerLevel level, Registry<T> registry, Args args) {
		JsonObject out = new JsonObject();
		out.addProperty("side", "server");
		out.addProperty("registry", registry.key().identifier().toString());
		if (args.has("id")) {
			Identifier id = args.id("id");
			Holder.Reference<T> holder = registry.get(id).orElseThrow(() -> new Failure("not_found", id + " is not in " + registry.key().identifier()));
			out.addProperty("id", id.toString());
			out.addProperty("raw_id", registry.getId(holder.value()));
			JsonArray tags = new JsonArray();
			holder.tags().map(tag -> tag.location().toString()).sorted().forEach(tags::add);
			out.add("tags", tags);
			return out;
		}
		String namespace = args.string("namespace", null);
		List<String> ids = registry.keySet().stream().filter(id -> namespace == null || id.getNamespace().equals(namespace)).map(Identifier::toString).sorted().toList();
		list(out, "ids", ids, args.integer("limit", 1, 100_000, 1000));
		return out;
	}

	private static void list(JsonObject out, String key, Collection<String> values, int limit) {
		out.addProperty("count", values.size());
		JsonArray array = new JsonArray();
		values.stream().limit(limit).forEach(array::add);
		out.add(key, array);
		if (values.size() > limit) out.addProperty("truncated", true);
	}

	public static JsonObject tag(ServerLevel level, Args args) {
		return tag(findRegistry(level.registryAccess(), args.string("registry")), args);
	}

	private static <T> JsonObject tag(Registry<T> registry, Args args) {
		Identifier id = args.id("id");
		var holders = registry.get(TagKey.create(registry.key(), id)).orElseThrow(() -> new Failure("not_found", "no tag " + id + " in " + registry.key().identifier()));
		JsonObject out = new JsonObject();
		out.addProperty("side", "server");
		out.addProperty("registry", registry.key().identifier().toString());
		out.addProperty("tag", id.toString());
		list(out, "ids", holders.stream().map(holder -> holder.unwrapKey().map(key -> key.identifier().toString()).orElse("unregistered")).sorted().toList(), args.integer("limit", 1, 100_000, 1000));
		return out;
	}

	public static JsonElement recipeJson(ServerLevel level, Identifier id) {
		ResourceKey<Recipe<?>> key = ResourceKey.create(Registries.RECIPE, id);
		return level.getServer().getRecipeManager().byKey(key)
				.map(holder -> encodeRecipe(level.registryAccess(), holder.value()))
				.orElse(null);
	}

	public static JsonElement encodeRecipe(RegistryAccess registries, Recipe<?> recipe) {
		return Recipe.DIRECT_CODEC.encodeStart(ops(registries), recipe).getOrThrow(message -> new Failure("unavailable", "this recipe cannot be written as JSON: " + message));
	}

	public static JsonObject recipe(ServerLevel level, Identifier id) {
		JsonElement recipe = recipeJson(level, id);
		if (recipe == null) throw new Failure("not_found", "no loaded recipe " + id);
		JsonObject out = new JsonObject();
		out.addProperty("side", "server");
		out.addProperty("id", id.toString());
		out.add("recipe", recipe);
		return out;
	}

	public static JsonObject summary(ServerPlayer player) {
		JsonObject out = new JsonObject();
		out.addProperty("name", player.getName().getString());
		out.addProperty("uuid", player.getStringUUID());
		out.add("pos", vec(player.position()));
		out.addProperty("dimension", player.level().dimension().identifier().toString());
		return out;
	}
}
