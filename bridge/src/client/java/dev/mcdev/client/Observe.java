package dev.mcdev.client;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcdev.Args;
import dev.mcdev.Call;
import dev.mcdev.Failure;
import dev.mcdev.Reads;
import dev.mcdev.Substitutions;
import dev.mcdev.World;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

/** What the client currently sees, which can differ from the server for a moment. */
final class Observe {
	private Observe() {
	}

	static JsonElement read(Call call, String target) {
		Args args = call.args;
		if (target.equals("components")) return components(call);
		return ClientBridge.TICK.run(call, () -> {
			if (target.equals("resource")) return resource(args.id("id"));
			Minecraft minecraft = ClientBridge.inWorld();
			return switch (target) {
				case "player" -> Reads.player(minecraft.player);
				case "inventory" -> {
					if (args.has("pos")) throw new Failure("unavailable", "the client only learns a container's contents from its open screen, use tree");
					yield Reads.playerInventory(minecraft.player);
				}
				case "block" -> {
					BlockPos pos = args.pos("pos");
					World.requireLoaded(minecraft.level, pos);
					yield Reads.block(minecraft.level, pos);
				}
				case "target" -> target(minecraft);
				case "sounds" -> Sounds.read(args);
				default -> throw Failure.badRequest(target + " has no client view");
			};
		});
	}

	static JsonObject hit(HitResult hit) {
		JsonObject out = new JsonObject();
		if (hit instanceof BlockHitResult block && block.getType() == HitResult.Type.BLOCK) {
			out.addProperty("hit", "block");
			out.add("pos", Reads.pos(block.getBlockPos()));
			out.addProperty("face", block.getDirection().getName());
			out.add("point", Reads.vec(hit.getLocation()));
		} else if (hit instanceof EntityHitResult entity) {
			out.addProperty("hit", "entity");
			out.addProperty("uuid", entity.getEntity().getStringUUID());
			out.addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getEntity().getType()).toString());
			out.add("point", Reads.vec(hit.getLocation()));
		} else {
			out.addProperty("hit", "miss");
		}
		return out;
	}

	private static JsonObject target(Minecraft minecraft) {
		ClientMc.pick();
		JsonObject out = Reads.observed(minecraft.level);
		HitResult hit = minecraft.hitResult;
		hit(hit).entrySet().forEach(field -> out.add(field.getKey(), field.getValue()));
		if (hit != null && hit.getType() != HitResult.Type.MISS) {
			out.addProperty("distance", World.round(hit.getLocation().distanceTo(minecraft.player.getEyePosition())));
		}
		return out;
	}

	private static JsonObject components(Call call) {
		Args args = call.args;
		boolean onClient = args.string("side", "server").equals("client");
		if (!args.has("slot")) {
			if (onClient) return ClientBridge.TICK.run(call, () -> Reads.components(ClientBridge.inWorld().level, Minecraft.getInstance().player.getMainHandItem()));
			return World.THREAD.run(call, () -> Reads.components(World.player().level(), World.player().getMainHandItem()));
		}
		int slot = args.integer("slot", 0, 10_000);
		long revision = args.revision();
		JsonObject[] seen = new JsonObject[1];
		int menuId = ClientBridge.TICK.run(call, () -> {
			Minecraft minecraft = ClientBridge.inWorld();
			Screens.slotCentre(Screens.require(revision), slot);
			AbstractContainerMenu menu = minecraft.player.containerMenu;
			if (onClient) seen[0] = Reads.components(minecraft.level, menu.getSlot(slot).getItem());
			return menu.containerId;
		});
		if (onClient) return seen[0];
		return World.THREAD.run(call, () -> {
			ServerPlayer player = World.player();
			if (player.containerMenu.containerId != menuId || slot >= player.containerMenu.slots.size()) throw new Failure("desync", "the server has a different menu open");
			return Reads.components(player.level(), player.containerMenu.getSlot(slot).getItem());
		});
	}

	static String hash(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static JsonObject resource(Identifier id) throws IOException {
		List<Resource> stack = Minecraft.getInstance().getResourceManager().getResourceStack(id);
		if (stack.isEmpty()) throw new Failure("not_found", "no loaded pack supplies " + id);
		JsonObject out = new JsonObject();
		out.addProperty("id", id.toString());
		out.addProperty("side", "client");
		Resource last = stack.get(stack.size() - 1);
		String winner = last.sourcePackId();
		out.addProperty("pack", winner);
		byte[] bytes;
		try (InputStream in = last.open()) {
			bytes = in.readAllBytes();
		}
		out.addProperty("bytes", bytes.length);
		out.addProperty("sha256", hash(bytes));
		out.addProperty("reloaded", Substitutions.isActive(PackType.CLIENT_RESOURCES, winner, id));
		JsonArray packs = new JsonArray();
		for (Resource resource : stack) packs.add(resource.sourcePackId());
		out.add("packs", packs);
		return out;
	}
}
