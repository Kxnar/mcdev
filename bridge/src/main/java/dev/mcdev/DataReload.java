package dev.mcdev;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.PackType;

/** Applies edited data files through one run of the game's own /reload. */
final class DataReload {
	/** What /reload rebuilds. Everything else is read once, when the world or the registries load. */
	private static final Set<String> RELOADABLE = Stream.of("recipe", "tags", "loot_table", "advancement", "function", "predicate", "item_modifier", "structure").map(Mc::folder).collect(Collectors.toSet());
	private static final String RECIPES = Mc.folder("recipe");

	private DataReload() {
	}

	private record Started(MinecraftServer server, List<Substitutions.Applied> applied, JsonArray skipped, Map<Identifier, JsonElement> recipes, CompletableFuture<Void> done) {
	}

	/** A reload whose caller stopped waiting. The game finishes it anyway. */
	private static Started unfinished;

	static JsonObject reload(Call call) {
		if (unfinished != null) {
			boolean current = World.THREAD.run(call, () -> World.server() == unfinished.server);
			if (current) finish(call, unfinished);
			else unfinished = null;
		}
		JsonArray skipped = new JsonArray();
		Started started = World.THREAD.run(call, () -> {
			MinecraftServer server = World.server();
			List<Substitutions.Edit> edits = new ArrayList<>(Substitutions.prepare(PackType.SERVER_DATA, call.args, server.getResourceManager(), DataReload::merged, skipped));
			boolean named = call.args.has("id") || call.args.has("ids");
			Map<Identifier, JsonElement> recipes = new HashMap<>();
			for (Substitutions.Edit edit : List.copyOf(edits)) {
				Identifier id = edit.id();
				if (!RELOADABLE.contains(folder(id))) {
					String reason = "/reload does not cover " + folder(id) + " files";
					if (named) throw new Failure("restart_required", reason);
					JsonObject one = new JsonObject();
					one.addProperty("file", id.toString());
					one.addProperty("reason", reason);
					skipped.add(one);
					edits.remove(edit);
					continue;
				}
				if (!id.getPath().endsWith(".json")) continue;
				// Checking first keeps a typo from disturbing the running game.
				JsonElement json = parse(id, edit.bytes());
				if (folder(id).equals(RECIPES)) recipes.put(id, Mc.normalise(server, id, json));
			}
			if (edits.isEmpty()) return null;
			List<Substitutions.Applied> applied = Substitutions.put(edits);
			return unfinished = new Started(server, applied, skipped, recipes, server.reloadResources(server.getPackRepository().getSelectedIds()));
		});
		return started == null ? Substitutions.nothing(skipped) : finish(call, started);
	}

	private static JsonObject finish(Call call, Started started) {
		return World.THREAD.await(call, () -> "the game is still reloading. It goes on, and the next reload waits for it", () -> {
			if (!started.done.isDone()) return null;
			unfinished = null;
			MinecraftServer server = started.server;
			if (started.done.isCompletedExceptionally()) {
				throw Substitutions.undo(started.applied, "Minecraft rejected the reload: " + Failure.of(started.done).getMessage());
			}
			JsonObject out = Substitutions.result(started.applied, edit -> {
				Identifier id = edit.id();
				if (!Substitutions.effective(edit, server.getResourceManager(), merged(id))) {
					throw Substitutions.undo(started.applied, id + " did not become the effective file");
				}
				JsonObject file = new JsonObject();
				JsonElement wanted = started.recipes.get(id);
				if (wanted == null) return file;
				JsonElement live = Mc.recipe(server.overworld(), recipeId(id));
				if (!wanted.equals(live)) throw Substitutions.undo(started.applied, "the loaded recipe " + id + " differs from the file");
				file.add("recipe", live);
				return file;
			});
			Substitutions.applied(started.applied);
			if (!started.skipped.isEmpty()) out.add("restart_required", started.skipped);
			out.addProperty("side", "server");
			out.addProperty("tick", World.tick(server));
			return out;
		});
	}

	private static String folder(Identifier id) {
		return id.getPath().split("/", 2)[0];
	}

	private static boolean merged(Identifier id) {
		return folder(id).equals("tags");
	}

	private static Identifier recipeId(Identifier file) {
		String path = file.getPath();
		return file.withPath(path.substring(RECIPES.length() + 1, path.length() - ".json".length()));
	}

	private static JsonElement parse(Identifier id, byte[] bytes) {
		try {
			return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
		} catch (JsonParseException e) {
			throw new Failure("invalid_resource", id + " is not valid JSON, nothing was changed: " + e.getMessage());
		}
	}
}
