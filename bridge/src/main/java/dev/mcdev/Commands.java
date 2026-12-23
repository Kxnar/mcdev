package dev.mcdev;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

/** World setup through Minecraft's own command dispatcher. */
final class Commands {
	private Commands() {
	}

	private static final class Feedback implements CommandSource {
		final List<String> lines = new ArrayList<>();

		@Override
		public void sendSystemMessage(Component message) {
			this.lines.add(message.getString());
		}

		@Override
		public boolean acceptsSuccess() {
			return true;
		}

		@Override
		public boolean acceptsFailure() {
			return true;
		}

		@Override
		public boolean shouldInformAdmins() {
			return false;
		}
	}

	static JsonObject run(String command) {
		MinecraftServer server = World.server();
		ServerPlayer player = World.playerOrNull();
		Feedback feedback = new Feedback();
		boolean[] reported = new boolean[1];
		boolean[] succeeded = new boolean[1];
		int[] value = new int[1];
		CommandSourceStack source = (player == null ? server.createCommandSourceStack() : player.createCommandSourceStack())
				.withSource(feedback)
				.withPermission(LevelBasedPermissionSet.OWNER)
				.withCallback((success, result) -> {
					reported[0] = true;
					succeeded[0] |= success;
					value[0] = result;
				});
		server.getCommands().performPrefixedCommand(source, command);
		JsonArray lines = new JsonArray();
		feedback.lines.forEach(lines::add);
		JsonObject out = new JsonObject();
		out.addProperty("command", command);
		out.addProperty("result", value[0]);
		out.add("feedback", lines);
		out.addProperty("tick", World.tick(server));
		if (!reported[0] || !succeeded[0]) {
			throw new Failure("command_failed", feedback.lines.isEmpty() ? "the command did not succeed" : String.join("\n", feedback.lines), out);
		}
		return out;
	}

	private static String in(Args args, String command) {
		return args.has("dimension") ? "execute in " + World.level(args).dimension().identifier() + " run " + command : command;
	}

	static JsonObject teleport(Args args) {
		World.player();
		double[] to = args.position("to");
		String command = String.format(Locale.ROOT, "tp @s %s %s %s", plain(to[0]), plain(to[1]), plain(to[2]));
		if (args.has("yaw") || args.has("pitch")) {
			command += " " + (args.has("yaw") ? plain(args.number("yaw", -360, 360)) : "~") + " " + (args.has("pitch") ? plain(args.number("pitch", -90, 90)) : "~");
		}
		return run(in(args, command));
	}

	/** Always with a decimal point, because commands move whole numbers to the block centre. */
	private static String plain(double value) {
		return new java.math.BigDecimal(Double.toString(value)).toPlainString();
	}

	static JsonObject setBlock(Args args) {
		BlockPos pos = args.pos("pos");
		World.requireLoaded(World.level(args), pos);
		return run(in(args, "setblock " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " " + args.string("block")));
	}

	static JsonObject give(Args args) {
		World.player();
		return run("give @s " + args.string("item") + " " + args.integer("count", 1, 6400, 1));
	}

	/** Matches the block, and any properties the caller spelled out. */
	static JsonObject awaitBlock(Call call) {
		BlockPos pos = call.args.pos("pos");
		String text = call.args.string("block");
		BlockStateParser.BlockResult wanted = World.THREAD.run(call, () -> {
			try {
				return BlockStateParser.parseForBlock(World.server().registryAccess().lookupOrThrow(Registries.BLOCK), text, false);
			} catch (CommandSyntaxException e) {
				throw Failure.badRequest(e.getMessage());
			}
		});
		String[] last = {"not loaded"};
		return World.THREAD.await(call, () -> pos.toShortString() + " did not become " + text + ", last seen " + last[0], () -> {
			ServerLevel level = World.level(call.args);
			if (!Reads.isLoaded(level, pos)) return null;
			BlockState state = level.getBlockState(pos);
			last[0] = BlockStateParser.serialize(state);
			return matches(state, wanted) ? Reads.block(level, pos) : null;
		});
	}

	private static boolean matches(BlockState state, BlockStateParser.BlockResult wanted) {
		if (!state.is(wanted.blockState().getBlock())) return false;
		for (Map.Entry<Property<?>, Comparable<?>> property : wanted.properties().entrySet()) {
			if (!state.getValue(property.getKey()).equals(property.getValue())) return false;
		}
		return true;
	}
}
