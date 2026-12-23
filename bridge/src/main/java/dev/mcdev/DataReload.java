package dev.mcdev;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.PackType;
import net.minecraft.world.item.crafting.Recipe;

/** Applies one edited data file through the game's own /reload. */
final class DataReload {
	/** What /reload rebuilds. Everything else is read once, when the world or the registries load. */
	private static final Set<String> RELOADABLE = Set.of("recipe", "tags", "loot_table", "advancement", "function", "predicate", "item_modifier", "structure");

	private DataReload() {
	}

	static JsonObject reload(Call call) {
		Identifier id = call.args.id("id");
		String folder = id.getPath().split("/", 2)[0];
		if (!RELOADABLE.contains(folder)) throw new Failure("restart_required", "/reload does not cover " + folder + " files");
		boolean merged = folder.equals("tags");
		boolean recipe = folder.equals("recipe") && id.getPath().endsWith(".json");

		record Started(Substitutions.Edit edit, byte[] previous, JsonElement wanted, CompletableFuture<Void> done) {
		}
		Started started = World.THREAD.run(call, () -> {
			MinecraftServer server = World.server();
			Substitutions.Edit edit = Substitutions.prepare(PackType.SERVER_DATA, id, server.getResourceManager(), merged);
			// Checking first keeps a typo from disturbing the running game.
			JsonElement json = id.getPath().endsWith(".json") ? parse(id, edit.bytes()) : null;
			JsonElement wanted = recipe ? normalise(server, id, json) : null;
			byte[] previous = Substitutions.put(edit);
			return new Started(edit, previous, wanted, server.reloadResources(server.getPackRepository().getSelectedIds()));
		});
		return World.THREAD.await(call, () -> {
			throw Substitutions.undo(started.edit, started.previous, "reloading " + id + " did not finish in time");
		}, () -> {
			if (!started.done.isDone()) return null;
			MinecraftServer server = World.server();
			if (started.done.isCompletedExceptionally()) {
				throw Substitutions.undo(started.edit, started.previous, "Minecraft rejected the reload: " + started.done.exceptionNow().getMessage());
			}
			if (!Substitutions.effective(started.edit, server.getResourceManager(), merged)) {
				throw Substitutions.undo(started.edit, started.previous, id + " did not become the effective file");
			}
			JsonObject out = new JsonObject();
			out.addProperty("id", id.toString());
			out.addProperty("side", "server");
			out.addProperty("pack", started.edit.pack());
			out.addProperty("source", started.edit.file().toString());
			out.addProperty("tick", World.tick(server));
			if (recipe) {
				JsonElement live = Reads.recipeJson(server.overworld(), recipeId(id));
				if (!started.wanted.equals(live)) throw Substitutions.undo(started.edit, started.previous, "the loaded recipe " + id + " differs from the file");
				out.add("recipe", live);
			}
			return out;
		});
	}

	private static Identifier recipeId(Identifier file) {
		String path = file.getPath();
		return file.withPath(path.substring("recipe/".length(), path.length() - ".json".length()));
	}

	private static JsonElement parse(Identifier id, byte[] bytes) {
		try {
			return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
		} catch (JsonParseException e) {
			throw new Failure("invalid_resource", id + " is not valid JSON, nothing was changed: " + e.getMessage());
		}
	}

	private static JsonElement normalise(MinecraftServer server, Identifier id, JsonElement json) {
		Recipe<?> parsed = Recipe.DIRECT_CODEC.parse(Reads.ops(server.registryAccess()), json)
				.getOrThrow(message -> new Failure("invalid_resource", id + " is not a valid recipe, nothing was changed: " + message));
		return Reads.encodeRecipe(server.registryAccess(), parsed);
	}
}
