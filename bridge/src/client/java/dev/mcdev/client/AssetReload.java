package dev.mcdev.client;

import java.util.concurrent.CompletableFuture;

import com.google.gson.JsonObject;
import dev.mcdev.Call;
import dev.mcdev.Substitutions;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;

/** Applies one edited asset through the game's own resource reload. */
final class AssetReload {
	private AssetReload() {
	}

	private record Started(Substitutions.Edit edit, byte[] previous, CompletableFuture<Void> done) {
	}

	/** Definitions gather every pack's copy instead of taking the last one. */
	private static boolean merged(Identifier id) {
		return id.getPath().startsWith("lang/") || id.getPath().startsWith("font/") || id.getPath().startsWith("atlases/") || id.getPath().equals("sounds.json");
	}

	static JsonObject reload(Call call) {
		Identifier id = call.args.id("id");
		boolean merged = merged(id);
		Started started = ClientBridge.TICK.run(call, () -> {
			Minecraft minecraft = Minecraft.getInstance();
			Substitutions.Edit edit = Substitutions.prepare(PackType.CLIENT_RESOURCES, id, minecraft.getResourceManager(), merged);
			byte[] previous = Substitutions.put(edit);
			return new Started(edit, previous, minecraft.reloadResourcePacks());
		});
		// A failed reload never completes its future, but it does take the loading overlay away.
		ClientBridge.FRAME.await(call, () -> {
			throw Substitutions.undo(started.edit, started.previous, "reloading " + id + " did not finish in time");
		}, () -> Minecraft.getInstance().gui.overlay() == null ? Boolean.TRUE : null);
		ClientBridge.TICK.run(call, () -> {
			if (!started.done.isDone() || started.done.isCompletedExceptionally()) {
				throw Substitutions.undo(started.edit, started.previous, "Minecraft rejected the reload, see the game log");
			}
			if (!Substitutions.effective(started.edit, Minecraft.getInstance().getResourceManager(), merged)) {
				throw Substitutions.undo(started.edit, started.previous, id + " did not become the effective file");
			}
			return true;
		});
		Frames.next(call);
		JsonObject out = new JsonObject();
		out.addProperty("id", id.toString());
		out.addProperty("side", "client");
		out.addProperty("pack", started.edit.pack());
		out.addProperty("source", started.edit.file().toString());
		out.addProperty("sha256", Observe.hash(started.edit.bytes()));
		out.addProperty("frame", Frames.count());
		return out;
	}
}
