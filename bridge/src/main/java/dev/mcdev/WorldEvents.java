package dev.mcdev;

import com.google.gson.JsonObject;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Records what happens in the test world. Called by mixins on the server thread. */
public final class WorldEvents {
	private WorldEvents() {
	}

	private static void add(String kind, ServerLevel level, JsonObject detail) {
		detail.addProperty("dimension", level.dimension().identifier().toString());
		Bridge.EVENTS.add(kind, "server", level.getGameTime(), detail);
	}

	private static void describe(JsonObject out, String key, Entity entity) {
		out.addProperty(key, entity.getStringUUID());
		out.addProperty(key + "_type", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
	}

	public static void block(ServerLevel level, BlockPos pos, BlockState from, BlockState to) {
		// Chunk generation can report from worker threads. Those are not changes to a loaded world.
		if (!World.loaded() || !level.getServer().isSameThread() || from == to) return;
		JsonObject out = new JsonObject();
		out.add("pos", Reads.pos(pos));
		out.addProperty("from", BlockStateParser.serialize(from));
		out.addProperty("to", BlockStateParser.serialize(to));
		add("block", level, out);
	}

	public static void pickup(LivingEntity by, Entity taken, int count) {
		if (!World.loaded() || !(by.level() instanceof ServerLevel level)) return;
		JsonObject out = new JsonObject();
		describe(out, "by", by);
		describe(out, "taken", taken);
		out.addProperty("count", count);
		// The stack is already empty when all of it was taken, and an empty stack claims to be air.
		if (taken instanceof ItemEntity item && item.getItem().item != null) out.addProperty("item", BuiltInRegistries.ITEM.getKey(item.getItem().item.value()).toString());
		add("pickup", level, out);
	}

	public static void damage(LivingEntity hurt, DamageSource source, float amount) {
		if (!World.loaded() || !(hurt.level() instanceof ServerLevel level)) return;
		JsonObject out = new JsonObject();
		describe(out, "entity", hurt);
		out.addProperty("amount", amount);
		out.addProperty("health", hurt.getHealth());
		out.addProperty("source", source.getMsgId());
		if (source.getEntity() != null) describe(out, "attacker", source.getEntity());
		add("damage", level, out);
		if (hurt.isDeadOrDying()) {
			JsonObject death = new JsonObject();
			describe(death, "entity", hurt);
			death.addProperty("source", source.getMsgId());
			death.add("pos", Reads.vec(hurt.position()));
			add("death", level, death);
		}
	}
}
