package dev.mcdev.client;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcdev.Call;
import dev.mcdev.Failure;
import dev.mcdev.Substitutions;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;

/** Applies edited assets through one of the game's own resource reloads. */
final class AssetReload {
	private AssetReload() {
	}

	private record Started(List<Substitutions.Applied> applied, JsonArray skipped, CompletableFuture<Void> done) {
	}

	/** A reload whose caller stopped waiting. The game finishes it anyway. */
	private static Started unfinished;

	/** Definitions gather every pack's copy instead of taking the last one. */
	private static boolean merged(Identifier id) {
		return id.getPath().startsWith("lang/") || id.getPath().startsWith("font/") || id.getPath().startsWith("atlases/") || id.getPath().equals("sounds.json");
	}

	static JsonObject reload(Call call) {
		if (unfinished != null) finish(call, unfinished);
		JsonArray skipped = new JsonArray();
		Started started = ClientBridge.TICK.run(call, () -> {
			Minecraft minecraft = Minecraft.getInstance();
			List<Substitutions.Edit> edits = Substitutions.prepare(PackType.CLIENT_RESOURCES, call.args, minecraft.getResourceManager(), AssetReload::merged, skipped);
			if (edits.isEmpty()) return null;
			List<Substitutions.Applied> applied = Substitutions.put(edits);
			return unfinished = new Started(applied, skipped, minecraft.reloadResourcePacks());
		});
		if (started == null) return Substitutions.nothing(skipped);
		return finish(call, started);
	}

	private static JsonObject finish(Call call, Started started) {
		// A failed reload never completes its future, but it does take the loading overlay away.
		ClientBridge.FRAME.await(call, () -> "the game is still reloading. It goes on, and the next reload waits for it", () -> ClientMc.overlay() == null ? Boolean.TRUE : null);
		unfinished = null;
		ClientBridge.TICK.run(call, () -> {
			if (!started.done.isDone() || started.done.isCompletedExceptionally()) {
				throw Substitutions.undo(started.applied, "Minecraft rejected the reload, see the game log");
			}
			for (Substitutions.Applied one : started.applied) {
				Identifier id = one.edit().id();
				if (!Substitutions.effective(one.edit(), Minecraft.getInstance().getResourceManager(), merged(id))) {
					throw Substitutions.undo(started.applied, id + " did not become the effective file");
				}
			}
			return true;
		});
		Substitutions.applied(started.applied);
		Frames.next(call);
		JsonObject out = Substitutions.result(started.applied, edit -> {
			JsonObject file = new JsonObject();
			file.addProperty("sha256", Observe.hash(edit.bytes()));
			return file;
		});
		if (!started.skipped.isEmpty()) out.add("restart_required", started.skipped);
		out.addProperty("side", "client");
		out.addProperty("frame", Frames.count());
		return out;
	}
}
