package dev.mcdev;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

/** World setup through Minecraft's own command dispatcher. */
final class Commands {
	private Commands() {
	}

	/** What a command says when the world already is the way it asks for. */
	private static final Pattern NOTHING_TO_DO = Pattern.compile("(?:commands\\.)?(?:" + String.join("|",
			"(?:fill|setblock|clone|data\\.merge|tag\\.(?:add|remove)|recipe\\.(?:give|take)|whitelist\\.(?:add|remove)|(?:de)?op|(?:ban|pardon)(?:ip)?"
					+ "|datapack\\.(?:enable|disable)|scoreboard\\.players\\.enable|worldborder\\.(?:center|damage\\.(?:amount|buffer)|warning\\.(?:distance|time)))\\.failed",
			"clear\\.failed\\.(?:single|multiple)", "effect\\.clear\\.(?:everything|specific)\\.failed.*", "advancement\\.(?:grant|revoke)\\..*\\.failure",
			"forceload\\.(?:added|removed)\\.failure", "difficulty\\.failure", "fillbiome\\.no_changes", "worldborder\\.set\\.failed\\.nochange",
			"schedule\\.cleared\\.failure", ".*\\.unchanged(?:\\..*)?", ".*\\.already(?:Empty|Set|Enabled|Disabled)") + ")");

	private static final class Feedback implements CommandSource {
		final List<String> lines = new ArrayList<>();
		/** The translation key of each line that reports a failure, or its text. Minecraft makes those red. */
		final List<String> failures = new ArrayList<>();

		@Override
		public void sendSystemMessage(Component message) {
			this.lines.add(message.getString());
			if (!TextColor.fromLegacyFormat(ChatFormatting.RED).equals(message.getStyle().getColor())) return;
			Component said = message.getSiblings().size() == 1 ? message.getSiblings().get(0) : message;
			this.failures.add(said.getContents() instanceof TranslatableContents text ? text.getKey() : said.getString());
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

	/** What became of one command. */
	private record Outcome(boolean succeeded, boolean nothingToDo, int result, List<String> feedback) {
		String message() {
			return this.feedback.isEmpty() ? "the command did not succeed" : String.join("\n", this.feedback);
		}

		JsonObject json(String command) {
			JsonArray lines = new JsonArray();
			this.feedback.forEach(lines::add);
			JsonObject out = new JsonObject();
			out.addProperty("command", command);
			out.addProperty("result", this.result);
			if (this.nothingToDo) out.addProperty("changed", false);
			out.add("feedback", lines);
			out.addProperty("tick", World.tick(World.server()));
			return out;
		}
	}

	private static Outcome perform(String command) {
		MinecraftServer server = World.server();
		ServerPlayer player = World.playerOrNull();
		Feedback feedback = new Feedback();
		boolean[] reported = new boolean[1];
		boolean[] succeeded = new boolean[1];
		int[] value = new int[1];
		CommandSourceStack source = Mc.owner((player == null ? server.createCommandSourceStack() : player.createCommandSourceStack()).withSource(feedback), (success, result) -> {
			reported[0] = true;
			succeeded[0] |= success;
			value[0] = result;
		});
		server.getCommands().performPrefixedCommand(source, command);
		// Later versions run a function without a result unless it returns one. Then only its line says that it ran.
		if (!reported[0] && FUNCTION.matcher(command).find() && !feedback.lines.isEmpty() && feedback.failures.isEmpty()) succeeded[0] = true;
		boolean nothing = !succeeded[0] && !feedback.failures.isEmpty() && feedback.failures.stream().allMatch(failure ->
				NOTHING_TO_DO.matcher(failure).matches() || failure.equals("argument.entity.notfound.entity") && KILL.matcher(command).find());
		return new Outcome(succeeded[0] || nothing, nothing, value[0], feedback.lines);
	}

	private static final Pattern FUNCTION = Pattern.compile("(?:^/?|\\brun )function "), KILL = Pattern.compile("(?:^/?|\\brun )kill ");

	static JsonObject run(String command) {
		Outcome outcome = perform(command);
		if (!outcome.succeeded) throw new Failure("command_failed", outcome.message(), outcome.json(command));
		return outcome.json(command);
	}

	/** Whole numbers within bounds written as 3, 3.., ..3 or 1..3, like in Minecraft's commands. */
	private record Range(long min, long max) {
		private static final Pattern SHAPE = Pattern.compile("(-?\\d{1,10})?(\\.\\.)?(-?\\d{1,10})?");

		static Range parse(String text) {
			var parts = SHAPE.matcher(text);
			boolean valid = parts.matches() && (parts.group(2) == null ? parts.group(1) != null && parts.group(3) == null : parts.group(1) != null || parts.group(3) != null);
			if (!valid) throw Failure.badRequest("result must be a number or a range such as 50.., ..5 or 1..5, not " + text);
			long min = parts.group(1) == null ? Long.MIN_VALUE : Long.parseLong(parts.group(1));
			long max = parts.group(3) != null ? Long.parseLong(parts.group(3)) : parts.group(2) == null ? min : Long.MAX_VALUE;
			return new Range(min, max);
		}

		boolean holds(long value) {
			return value >= this.min && value <= this.max;
		}
	}

	/** Runs a command after every tick until it succeeds, or until its result is in the range asked for. */
	static JsonObject awaitCommand(Call call) {
		String text = call.args.string("command").strip();
		String command = text.startsWith("if ") || text.startsWith("unless ") ? "execute " + text : text;
		Range wanted = call.args.has("result") ? Range.parse(call.args.string("result")) : null;
		int limit = call.args.integer("ticks", 1, 1_728_000, 0);
		World.THREAD.run(call, () -> {
			// A mistake in it would otherwise look like a condition that is never met.
			Mc.requireValid(World.server(), command);
			return true;
		});
		long[] start = {-1}, last = {-1};
		Outcome[] seen = {null};
		java.util.function.Supplier<String> pending = () -> "`" + command + "` " + (seen[0] == null ? "was never tried"
				: wanted != null && seen[0].succeeded ? "last gave " + seen[0].result : "last failed: " + seen[0].message());
		GameThread.Probe<JsonObject> probe = () -> {
			MinecraftServer server = World.server();
			long now = World.tick(server);
			if (start[0] < 0) start[0] = now;
			// Passes that advanced nothing cannot have changed the answer.
			if (now == last[0]) return null;
			last[0] = now;
			Outcome outcome = seen[0] = perform(command);
			if (wanted == null ? outcome.succeeded && !outcome.nothingToDo : outcome.succeeded && wanted.holds(outcome.result)) {
				JsonObject out = outcome.json(command);
				out.addProperty("ran", now - start[0]);
				return out;
			}
			if (Mc.paused(server) || Mc.ticks(server).isFrozen()) throw new Failure("paused", "not met, and no ticks run that could change it. Resume or close the pause menu first. " + pending.get(), outcome.json(command));
			if (limit > 0 && now - start[0] >= limit) {
				JsonObject detail = outcome.json(command);
				detail.addProperty("ran", now - start[0]);
				throw new Failure("not_met", "not met after " + limit + " ticks: " + pending.get(), detail);
			}
			return null;
		};
		if (!call.args.has("rate")) return World.THREAD.await(call, pending, probe);
		return Clock.atRate(call, (float) call.args.number("rate", 1, 10_000), () -> World.THREAD.await(call, pending, probe));
	}

	private static String in(Args args, String command) {
		return args.has("dimension") ? "execute in " + Mc.id(World.level(args).dimension()) + " run " + command : command;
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
				return BlockStateParser.parseForBlock(World.server().overworld().holderLookup(Registries.BLOCK), text, false);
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
