package dev.mcdev.client;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import com.google.gson.JsonObject;
import dev.mcdev.Call;
import dev.mcdev.Substitutions;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;

/** Applies edited assets through one of the game's own resource reloads. */
final class AssetReload {
	private AssetReload() {
	}

	private record Started(List<Substitutions.Applied> applied, CompletableFuture<Void> done) {
	}

	/** Definitions gather every pack's copy instead of taking the last one. */
	private static boolean merged(Identifier id) {
		return id.getPath().startsWith("lang/") || id.getPath().startsWith("font/") || id.getPath().startsWith("atlases/") || id.getPath().equals("sounds.json");
	}

	static JsonObject reload(Call call) {
		Started started = ClientBridge.TICK.run(call, () -> {
			Minecraft minecraft = Minecraft.getInstance();
			List<Substitutions.Edit> edits = Substitutions.prepare(PackType.CLIENT_RESOURCES, call.args, minecraft.getResourceManager(), AssetReload::merged);
			List<Substitutions.Applied> applied = Substitutions.put(edits);
			return new Started(applied, minecraft.reloadResourcePacks());
		});
		// A failed reload never completes its future, but it does take the loading overlay away.
		ClientBridge.FRAME.await(call, () -> {
			throw Substitutions.undo(started.applied, "the reload did not finish in time");
		}, () -> ClientMc.overlay() == null ? Boolean.TRUE : null);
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
		Frames.next(call);
		JsonObject out = Substitutions.result(started.applied, edit -> {
			JsonObject file = new JsonObject();
			file.addProperty("sha256", Observe.hash(edit.bytes()));
			return file;
		});
		out.addProperty("side", "client");
		out.addProperty("frame", Frames.count());
		return out;
	}
}
