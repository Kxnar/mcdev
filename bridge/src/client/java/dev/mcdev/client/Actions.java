package dev.mcdev.client;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import dev.mcdev.Args;
import dev.mcdev.Call;
import dev.mcdev.Failure;
import dev.mcdev.GameClock;
import dev.mcdev.Mc;
import dev.mcdev.Reads;
import dev.mcdev.World;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Player and screen input. Each action runs on its request's thread and touches the game in short steps. */
final class Actions {
	private static final int MAX_TICKS = 1200;
	/** How long an aimed press may wait for the game to act on it, in ticks. */
	private static final int FIRE_TICKS = 20;
	/** How much of a frame looking for a way may take. */
	private static final long SEARCH_NANOS = 15_000_000;
	/** Escape may first go to a text field or a list of suggestions. */
	private static final int CLOSE_TRIES = 3, CLOSE_LIMIT = 20;
	private static final double ARRIVED = 0.35, FOLLOW_DISTANCE = 2;

	private enum Action { LOOK, MOVE, USE, ATTACK, PLACE, INTERACT, KEY, CLOSE, CLICK, TYPE, HOVER, DRAG, SCROLL, DIG, GOTO, FOLLOW }

	private enum Way { FORWARD, BACK, LEFT, RIGHT, JUMP, SNEAK }

	private enum Button { LEFT, RIGHT, MIDDLE }

	private Actions() {
	}

	static JsonElement act(Call call) {
		Args args = call.args;
		Action action = args.choice("action", Action.class, null);
		switch (action) {
			case LOOK -> args.only("yaw", "pitch", "pos", "at", "face", "uuid", "over");
			case MOVE -> args.only("direction", "ticks", "sprint");
			case USE -> args.only("ticks", "modifiers");
			case ATTACK -> args.only("ticks", "modifiers", "uuid", "pos", "face");
			case PLACE -> args.only("pos", "face", "modifiers");
			case INTERACT -> args.only("pos", "face", "uuid", "modifiers");
			case KEY -> args.only("key", "ticks", "modifiers", "revision");
			case CLOSE -> args.only();
			case CLICK -> args.only("slot", "widget", "part", "xy", "revision", "button", "modifiers", "double");
			case TYPE -> args.only("text", "revision", "replace");
			case HOVER -> args.only("slot", "widget", "part", "xy", "revision");
			case DRAG -> args.only("slot", "xy", "to_slot", "to_xy", "revision", "button", "modifiers");
			case SCROLL -> args.only("amount", "slot", "widget", "part", "xy", "revision", "modifiers");
			case DIG -> args.only("pos", "face");
			case GOTO -> args.only("pos", "via", "sprint");
			case FOLLOW -> args.only("uuid", "ticks", "sprint");
		}
		// Where the player is and looks is all these change, and they say so themselves.
		boolean moves = action == Action.LOOK || action == Action.MOVE || action == Action.GOTO || action == Action.FOLLOW || action == Action.HOVER;
		try (Held held = new Held()) {
			Changes before = moves ? null : ClientBridge.TICK.run(call, Changes::new);
			if (args.has("modifiers")) hold(call, held);
			JsonObject out = switch (action) {
				case LOOK -> look(call);
				case MOVE -> move(call, held);
				case USE -> press(call, held, false, null, args.integer("ticks", 1, MAX_TICKS, 1));
				case ATTACK -> attack(call, held);
				case PLACE -> place(call, held);
				case INTERACT -> interact(call, held);
				case KEY -> key(call, held);
				case CLOSE -> close(call, held);
				case CLICK -> click(call, held);
				case TYPE -> type(call, held);
				case HOVER -> hover(call);
				case DRAG -> drag(call, held);
				case SCROLL -> scroll(call);
				case DIG -> dig(call, held);
				case GOTO -> travel(call, held);
				case FOLLOW -> follow(call, held, Reads.parseUuid(args.string("uuid")));
			};
			// Let the server handle what was sent, so the caller's next read shows its effect.
			if (World.loaded()) World.THREAD.next(call, 2);
			if (before != null) report(call, before, out);
			return out;
		}
	}

	/** Adds what the input changed. That it arrived does not mean it did anything. */
	private static void report(Call call, Changes before, JsonObject out) {
		JsonObject changed = ClientBridge.TICK.run(call, before::since);
		if (changed == null && World.loaded()) {
			// The server's answer may still be on its way.
			ClientBridge.TICK.next(call, 1);
			changed = ClientBridge.TICK.run(call, before::since);
		}
		if (changed == null) out.addProperty("changed", false);
		else out.add("changed", changed);
	}

	/** Runs a command the way the chat does, where client-side commands of mods are found first. */
	static JsonObject command(Call call, String command) {
		Changes before = ClientBridge.TICK.run(call, () -> {
			Minecraft minecraft = ClientBridge.inWorld();
			Changes now = new Changes();
			minecraft.getConnection().sendCommand(command.startsWith("/") ? command.substring(1) : command);
			return now;
		});
		World.THREAD.next(call, 2);
		JsonObject out = dispatched();
		report(call, before, out);
		return out;
	}

	private static void hold(Call call, Held held) {
		JsonElement list = call.args.element("modifiers");
		if (!list.isJsonArray() || list.getAsJsonArray().size() > 8) throw Failure.badRequest("modifiers must be a short list of keys");
		ClientBridge.TICK.run(call, () -> {
			List<InputConstants.Key> keys = new ArrayList<>();
			for (JsonElement name : list.getAsJsonArray()) keys.add(Input.named(name.getAsString()));
			keys.forEach(held::press);
			return true;
		});
		// Crouching and similar take a tick to reach the player.
		ClientBridge.TICK.next(call, 2);
	}

	// The player.

	/** The player, if nothing stands between it and the world. */
	private static Minecraft free() {
		Minecraft minecraft = ClientBridge.inWorld();
		if (ClientMc.screen() != null) {
			JsonObject detail = new JsonObject();
			detail.add("screen", Screens.describe(ClientMc.screen()));
			throw new Failure("screen_open", "a screen is open, use close first", detail);
		}
		if (ClientMc.overlay() != null) throw new Failure("not_ready", "resources are loading");
		return minecraft;
	}

	/** Waits until client and server agree on where the player is, what it holds and the block concerned. */
	private static void settle(Call call, BlockPos pos) {
		ClientBridge.TICK.run(call, Actions::free);
		record Server(boolean teleporting, ItemStack held, BlockState state) {
		}
		String[] wrong = {"the player"};
		Supplier<Failure> mismatch = () -> new Failure("desync", "client and server still disagree about " + wrong[0] + ", nothing was done");
		while (true) {
			if (call.remainingNanos() <= 0) throw mismatch.get();
			Server server = World.THREAD.run(call, () -> {
				ServerPlayer player = World.player();
				if (pos != null) World.requireLoaded(player.level(), pos);
				return new Server(player.connection.awaitingPositionFromClient != null, player.getMainHandItem().copy(), pos == null ? null : player.level().getBlockState(pos));
			});
			String difference = ClientBridge.TICK.run(call, () -> {
				Minecraft minecraft = free();
				if (server.teleporting) return "the player's position after a teleport";
				if (!ItemStack.matches(server.held, minecraft.player.getMainHandItem())) return "the held item";
				if (pos != null && minecraft.level.getBlockState(pos) != server.state) return "the block at " + pos.toShortString();
				return "";
			});
			if (difference.isEmpty()) return;
			wrong[0] = difference;
			try {
				ClientBridge.TICK.next(call, 1);
			} catch (Failure e) {
				if (e.code.equals("timeout")) throw mismatch.get();
				throw e;
			}
		}
	}

	private static JsonObject dispatched() {
		JsonObject out = new JsonObject();
		out.addProperty("dispatched", true);
		return out;
	}

	private static Direction face(Args args) {
		if (!args.has("face")) return null;
		Direction face = Direction.byName(args.string("face"));
		if (face == null) throw Failure.badRequest("unknown face " + args.string("face"));
		return face;
	}

	private static JsonObject look(Call call) {
		Args args = call.args;
		int ways = (args.has("pos") ? 1 : 0) + (args.has("at") ? 1 : 0) + (args.has("uuid") ? 1 : 0) + (args.has("yaw") || args.has("pitch") ? 1 : 0);
		if (ways != 1) throw Failure.badRequest("look needs one of pos, at, uuid, or yaw and pitch");
		BlockPos pos = args.has("pos") ? args.pos("pos") : null;
		double[] at = args.has("at") ? args.position("at") : null;
		UUID uuid = args.has("uuid") ? Reads.parseUuid(args.string("uuid")) : null;
		settle(call, pos);
		double over = args.number("over", 0, 60, 0);
		double[] way = ClientBridge.TICK.run(call, () -> {
			Minecraft minecraft = free();
			LocalPlayer player = minecraft.player;
			float yaw = player.getYRot(), pitch = player.getXRot();
			if (pos != null) {
				// Looking works at any distance, so fall back to the middle of the block.
				try {
					Aim.block(minecraft, pos, face(args));
				} catch (Failure e) {
					if (args.has("face")) throw e;
					Aim.at(player, Vec3.atCenterOf(pos));
				}
			} else if (at != null) {
				Aim.at(player, new Vec3(at[0], at[1], at[2]));
			} else if (uuid != null) {
				Entity entity = Aim.find(minecraft, uuid);
				Aim.at(player, entity.getBoundingBox().getCenter());
			} else {
				Aim.turn(player, args.number("yaw", -360, 360, player.getYRot()), args.number("pitch", -90, 90, player.getXRot()));
			}
			double[] turned = {yaw, pitch, player.getYRot(), player.getXRot()};
			if (over > 0) Aim.turn(player, yaw, pitch);
			return turned;
		});
		if (over > 0) {
			long start = GameClock.nanos();
			ClientBridge.FRAME.await(call, () -> "the turn did not finish in time", () -> {
				double part = View.eased((GameClock.nanos() - start) / 1e9 / over);
				Aim.turn(free().player, way[0] + net.minecraft.util.Mth.wrapDegrees(way[2] - way[0]) * part, way[1] + (way[3] - way[1]) * part);
				return part >= 1 ? Boolean.TRUE : null;
			});
		}
		ClientBridge.TICK.next(call, 1);
		return ClientBridge.TICK.run(call, () -> {
			Minecraft minecraft = ClientBridge.inWorld();
			ClientMc.pick();
			JsonObject out = dispatched();
			out.addProperty("yaw", World.round(net.minecraft.util.Mth.wrapDegrees(minecraft.player.getYRot())));
			out.addProperty("pitch", World.round(minecraft.player.getXRot()));
			out.add("target", Observe.hit(minecraft.hitResult));
			// Something can stand in between, and looking works farther than reaching.
			if (uuid != null) out.addProperty("on_target", Aim.onEntity(uuid).test(minecraft.hitResult));
			if (pos != null) out.addProperty("on_target", Aim.onBlock(pos, face(args)).test(minecraft.hitResult));
			return out;
		});
	}

	private static KeyMapping mapping(Options options, Way way) {
		return switch (way) {
			case FORWARD -> options.keyUp;
			case BACK -> options.keyDown;
			case LEFT -> options.keyLeft;
			case RIGHT -> options.keyRight;
			case JUMP -> options.keyJump;
			case SNEAK -> options.keyShift;
		};
	}

	private static JsonObject move(Call call, Held held) {
		Way way = call.args.choice("direction", Way.class, null);
		int ticks = call.args.integer("ticks", 1, MAX_TICKS, 20);
		boolean sprint = call.args.flag("sprint", false);
		settle(call, null);
		Vec3 from = ClientBridge.TICK.run(call, () -> {
			Minecraft minecraft = free();
			if (sprint) held.press(Input.bound(minecraft.options.keySprint));
			held.press(Input.bound(mapping(minecraft.options, way)));
			return minecraft.player.position();
		});
		ClientBridge.TICK.next(call, ticks);
		held.close();
		return ClientBridge.TICK.run(call, () -> {
			JsonObject out = dispatched();
			out.addProperty("ticks", ticks);
			out.add("from", Reads.vec(from));
			out.add("position", Reads.vec(ClientBridge.inWorld().player.position()));
			return out;
		});
	}

	/** Presses use or attack, checking the target at the moment the game acts on it. A null aim accepts whatever is there. */
	private static JsonObject press(Call call, Held held, boolean attack, Supplier<Predicate<HitResult>> aim, int ticks) {
		if (aim == null) settle(call, null);
		if (attack) {
			ClientBridge.TICK.await(call, () -> "the player is still recovering from its last attack", () -> free().missTime <= 0 ? Boolean.TRUE : null);
		}
		Input.Shot shot = ClientBridge.TICK.run(call, () -> {
			Minecraft minecraft = free();
			if (!attack && minecraft.player.isUsingItem()) throw new Failure("busy", "the player is already using an item");
			Input.Shot next = new Input.Shot(aim == null ? hit -> true : aim.get());
			Input.expect(next);
			held.press(Input.bound(attack ? minecraft.options.keyAttack : minecraft.options.keyUse));
			return next;
		});
		int[] waited = {0};
		// False if the game never got to act, because a mod read the key first.
		boolean fired = ClientBridge.TICK.await(call, () -> "the game did not act on the input", () -> {
			if (shot.fired > 0) return true;
			Minecraft minecraft = free();
			if ((attack ? minecraft.options.keyAttack : minecraft.options.keyUse).clickCount == 0) {
				if (minecraft.player.isUsingItem()) throw new Failure("not_dispatched", "the player is using an item, and the game ignores clicks meanwhile");
				return false;
			}
			if (++waited[0] >= FIRE_TICKS) throw new Failure("not_dispatched", "the game ignored the input, for example because the item or player is busy");
			return null;
		});
		if (shot.refused) {
			JsonObject detail = new JsonObject();
			detail.add("target", Observe.hit(shot.hit));
			throw new Failure("target_moved", "something else came under the crosshair, nothing was done", detail);
		}
		if (ticks > 1) ClientBridge.TICK.next(call, ticks - 1);
		held.close();
		JsonObject out = dispatched();
		if (fired) out.add("target", Observe.hit(shot.hit));
		if (!shot.reachedGame) out.addProperty("handled_by", "a mod");
		if (shot.fired > 1) {
			out.addProperty("times", shot.fired);
			if (ticks == 1) out.addProperty("warning", "the game acted " + shot.fired + " times on this one click, as it would for a person: the mod that cancels the click does not set rightClickDelay");
		}
		return out;
	}

	private static JsonObject attack(Call call, Held held) {
		Args args = call.args;
		int ticks = args.integer("ticks", 1, MAX_TICKS, 1);
		if (args.has("uuid")) {
			UUID uuid = Reads.parseUuid(args.string("uuid"));
			settle(call, null);
			return press(call, held, true, () -> Aim.entity(Minecraft.getInstance(), uuid), ticks);
		}
		if (args.has("pos")) {
			BlockPos pos = args.pos("pos");
			settle(call, pos);
			return press(call, held, true, () -> Aim.block(Minecraft.getInstance(), pos, face(args)), ticks);
		}
		return press(call, held, true, null, ticks);
	}

	private static JsonObject interact(Call call, Held held) {
		Args args = call.args;
		if (args.has("pos") == args.has("uuid")) throw Failure.badRequest("interact needs either pos or uuid");
		if (args.has("uuid")) {
			UUID uuid = Reads.parseUuid(args.string("uuid"));
			settle(call, null);
			return press(call, held, false, () -> Aim.entity(Minecraft.getInstance(), uuid), 1);
		}
		BlockPos pos = args.pos("pos");
		settle(call, pos);
		return press(call, held, false, () -> Aim.block(Minecraft.getInstance(), pos, face(args)), 1);
	}

	private static JsonObject place(Call call, Held held) {
		BlockPos pos = call.args.pos("pos");
		Direction face = face(call.args);
		settle(call, pos);
		return press(call, held, false, () -> {
			Minecraft minecraft = Minecraft.getInstance();
			if (minecraft.player.getMainHandItem().isEmpty()) throw new Failure("empty_hand", "the main hand is empty, select an item first");
			return Aim.support(minecraft, pos, face);
		}, 1);
	}

	private static JsonObject dig(Call call, Held held) {
		BlockPos pos = call.args.pos("pos");
		settle(call, pos);
		BlockState before = ClientBridge.TICK.run(call, () -> {
			Minecraft minecraft = free();
			BlockState state = minecraft.level.getBlockState(pos);
			if (!ClientMc.infiniteMaterials(minecraft.player) && state.getDestroyProgress(minecraft.player, minecraft.level, pos) <= 0) {
				throw new Failure("unbreakable", BlockStateParser.serialize(state) + " cannot be mined");
			}
			return state;
		});
		Predicate<HitResult> onBlock = Aim.onBlock(pos, null);
		long[] start = {0};
		ClientBridge.TICK.await(call, () -> "the player is still recovering from its last attack", () -> free().missTime <= 0 ? Boolean.TRUE : null);
		Input.Shot shot = ClientBridge.TICK.run(call, () -> {
			Minecraft minecraft = free();
			start[0] = minecraft.level.getGameTime();
			Input.Shot next = new Input.Shot(Aim.block(minecraft, pos, face(call.args)));
			Input.expect(next);
			held.press(Input.bound(minecraft.options.keyAttack));
			return next;
		});
		int[] lost = {0};
		long ticks = ClientBridge.TICK.await(call, () -> pos.toShortString() + " did not break in time" + (shot.reachedGame ? "" : ", and a mod took the click from the game"), () -> {
			Minecraft minecraft = free();
			if (minecraft.level.getBlockState(pos) != before) return minecraft.level.getGameTime() - start[0];
			lost[0] = onBlock.test(minecraft.hitResult) ? 0 : lost[0] + 1;
			if (lost[0] > 5) throw new Failure("target_lost", "the crosshair left " + pos.toShortString() + ", now on " + Observe.hit(minecraft.hitResult));
			return null;
		});
		held.close();
		World.THREAD.next(call, 2);
		return World.THREAD.run(call, () -> {
			BlockState now = World.player().level().getBlockState(pos);
			JsonObject out = dispatched();
			// The client predicts breaking. Only the server's answer counts.
			out.addProperty("broken", now != before);
			out.addProperty("block", BlockStateParser.serialize(now));
			out.addProperty("ticks", ticks);
			return out;
		});
	}

	// Walking.

	/** Presses a key only when its state changes. */
	private static void hold(Held held, InputConstants.Key key, boolean[] down, boolean wanted) {
		if (down[0] == wanted) return;
		down[0] = wanted;
		if (wanted) held.press(key);
		else held.release(key);
	}

	private static JsonObject travel(Call call, Held held) {
		Args args = call.args;
		List<BlockPos> stops = new ArrayList<>(args.has("via") ? args.positions("via", 64) : List.of());
		stops.add(args.pos("pos"));
		boolean sprint = args.flag("sprint", false);
		settle(call, null);
		if (sprint) {
			ClientBridge.TICK.run(call, () -> {
				held.press(Input.bound(free().options.keySprint));
				return true;
			});
		}
		int steps = 0, replans = 0;
		for (BlockPos stop : stops) {
			int tries = 0;
			while (true) {
				ClientBridge.TICK.await(call, () -> "the player did not land", () -> free().player.onGround() ? Boolean.TRUE : null);
				Route route = ClientBridge.TICK.run(call, () -> new Route(free().level, free().player, stop));
				while (!ClientBridge.TICK.run(call, () -> route.search(SEARCH_NANOS))) {
					// The game goes on drawing between slices.
				}
				List<Route.Step> way = ClientBridge.TICK.run(call, route::steps);
				if (along(call, held, way)) {
					steps += way.size() - 1;
					break;
				}
				replans++;
				if (++tries > 3) {
					JsonObject detail = new JsonObject();
					detail.add("position", ClientBridge.TICK.run(call, () -> Reads.vec(ClientBridge.inWorld().player.position())));
					throw new Failure("obstructed", "the player keeps getting stuck on the way to " + stop.toShortString(), detail);
				}
			}
		}
		held.close();
		JsonObject out = dispatched();
		out.addProperty("outcome", "arrived");
		out.addProperty("steps", steps);
		out.addProperty("replans", replans);
		out.add("position", ClientBridge.TICK.run(call, () -> Reads.vec(ClientBridge.inWorld().player.position())));
		return out;
	}

	/** Walks from step to step. False if the player got stuck or left the way, so it needs a new one. */
	private static boolean along(Call call, Held held, List<Route.Step> way) {
		InputConstants.Key[] keys = ClientBridge.TICK.run(call, () -> new InputConstants.Key[] {Input.bound(free().options.keyUp), Input.bound(free().options.keyJump)});
		boolean[] walking = {false}, jumping = {false};
		// The first step is where the player already stands.
		int[] at = {Math.min(1, way.size() - 1)}, stuck = {0};
		double[] best = {Double.MAX_VALUE};
		return ClientBridge.TICK.await(call, () -> "the walk did not finish in time", () -> {
			LocalPlayer player = free().player;
			while (true) {
				Vec3 goal = way.get(at[0]).point(), left = goal.subtract(player.position());
				double flat = Math.sqrt(left.x * left.x + left.z * left.z);
				boolean last = at[0] == way.size() - 1;
				if (flat < (last ? ARRIVED : 0.45) && Math.abs(left.y) < 0.6) {
					if (!last) {
						at[0]++;
						stuck[0] = 0;
						best[0] = Double.MAX_VALUE;
						continue;
					}
				} else {
					boolean lost = player.onGround() && Math.abs(left.y) > 1.3 && left.y > 0;
					if (left.length() < best[0] - 0.02) {
						best[0] = left.length();
						stuck[0] = 0;
					} else if (++stuck[0] > 20) {
						lost = true;
					}
					if (!lost) {
						if (flat > 0.1) Aim.turn(player, Math.toDegrees(Math.atan2(left.z, left.x)) - 90, 0);
						hold(held, keys[0], walking, flat > 0.2);
						hold(held, keys[1], jumping, left.y > 0.6 && player.onGround() && flat < 1.5);
						return null;
					}
				}
				hold(held, keys[0], walking, false);
				hold(held, keys[1], jumping, false);
				return flat < ARRIVED && last;
			}
		});
	}

	private static JsonObject follow(Call call, Held held, UUID leader) {
		Args args = call.args;
		int ticks = args.integer("ticks", 1, 72_000, 200);
		boolean sprint = args.flag("sprint", false);
		settle(call, null);
		InputConstants.Key forward = ClientBridge.TICK.run(call, () -> {
			if (sprint) held.press(Input.bound(free().options.keySprint));
			return Input.bound(free().options.keyUp);
		});
		boolean[] walking = {false};
		double[] best = {Double.MAX_VALUE};
		int[] stuck = {0}, passed = {0};
		Supplier<String> late = () -> "the walk did not finish in time" + (walking[0] ? "" : " and the player was standing still");
		String outcome = ClientBridge.TICK.await(call, late, () -> {
			Minecraft minecraft = free();
			LocalPlayer player = minecraft.player;
			Entity target = Aim.look(minecraft, leader);
			if (target == null || target.isRemoved()) return "target_lost";
			if (++passed[0] > ticks) return "followed";
			Vec3 way = target.position().subtract(player.position());
			double distance = Math.sqrt(way.x * way.x + way.z * way.z);
			boolean near = distance < FOLLOW_DISTANCE;
			hold(held, forward, walking, !near);
			if (near) {
				stuck[0] = 0;
				best[0] = Double.MAX_VALUE;
				return null;
			}
			if (distance > best[0] + 0.5) best[0] = distance;
			Aim.turn(player, Math.toDegrees(Math.atan2(way.z, way.x)) - 90, 0);
			if (distance < best[0] - 0.02) {
				best[0] = distance;
				stuck[0] = 0;
			} else if (++stuck[0] > 15) {
				return "obstructed";
			}
			Vec3 step = new Vec3(way.x, 0, way.z).normalize().scale(Math.min(0.7, distance));
			if (player.onGround() && !ground(minecraft, player, step)) return "drop_ahead";
			return null;
		});
		held.close();
		return ClientBridge.TICK.run(call, () -> {
			JsonObject out = dispatched();
			out.addProperty("outcome", outcome);
			out.add("position", Reads.vec(ClientBridge.inWorld().player.position()));
			Entity target = Aim.look(Minecraft.getInstance(), leader);
			if (target != null) out.addProperty("distance", World.round(target.distanceTo(ClientBridge.inWorld().player)));
			if (!outcome.equals("followed")) throw new Failure(outcome, "the walk stopped: " + outcome.replace('_', ' '), out);
			return out;
		});
	}

	/** Whether the player would land within three blocks after this step. */
	private static boolean ground(Minecraft minecraft, LocalPlayer player, Vec3 step) {
		return !minecraft.level.noCollision(player, player.getBoundingBox().move(step).expandTowards(0, -3, 0));
	}

	// Keys and screens.

	private static JsonObject key(Call call, Held held) {
		String name = call.args.string("key");
		int ticks = call.args.integer("ticks", 1, MAX_TICKS, 1);
		InputConstants.Key key = ClientBridge.TICK.run(call, () -> {
			if (call.args.has("revision")) Screens.requireRevision(call.args.revision());
			InputConstants.Key found = Input.named(name);
			held.press(found);
			return found;
		});
		ClientBridge.TICK.next(call, ticks);
		held.close();
		return screenResult(call, out -> out.addProperty("key", key.getName()));
	}

	/** Escape until no screen is open. With none open it does nothing, where Escape would open the pause menu. */
	private static JsonObject close(Call call, Held held) {
		JsonArray closed = new JsonArray();
		int tries = 0;
		while (true) {
			Screen open = ClientBridge.TICK.run(call, () -> {
				ClientBridge.inWorld();
				Screen screen = ClientMc.screen();
				if (screen != null) held.press(Input.named("escape"));
				return screen;
			});
			if (open == null) break;
			ClientBridge.TICK.next(call, 1);
			held.close();
			boolean stayed = ClientBridge.TICK.run(call, () -> ClientMc.screen() == open);
			if (!stayed) {
				closed.add(Screens.describe(open));
				tries = 0;
			} else if (++tries == CLOSE_TRIES) {
				JsonObject detail = new JsonObject();
				detail.add("screen", Screens.describe(open));
				throw new Failure("screen_open", "Escape does not close this screen. Read tree and click one of its buttons", detail);
			}
			if (closed.size() == CLOSE_LIMIT) throw new Failure("screen_open", "another screen opened each time one was closed");
		}
		return screenResult(call, out -> {
			out.addProperty("dispatched", !closed.isEmpty());
			out.add("closed", closed);
		});
	}

	private static JsonObject type(Call call, Held held) {
		String text = call.args.string("text");
		boolean replace = call.args.flag("replace", false);
		ClientBridge.TICK.run(call, () -> {
			if (ClientMc.screen() == null) throw new Failure("no_screen", "no screen is open to type into");
			if (call.args.has("revision")) Screens.requireRevision(call.args.revision());
			if (replace) {
				// What a person presses to select all of a field.
				for (String key : new String[] {"control", "a"}) held.press(Input.named(key));
				for (String key : new String[] {"a", "control"}) held.release(Input.named(key));
				if (text.isEmpty()) {
					held.press(Input.named("backspace"));
					held.release(Input.named("backspace"));
				}
			}
			Input.type(text);
			return true;
		});
		return screenResult(call, out -> {
		});
	}

	private static JsonObject screenResult(Call call, java.util.function.Consumer<JsonObject> more) {
		Frames.next(call);
		return ClientBridge.TICK.run(call, () -> {
			JsonObject out = dispatched();
			more.accept(out);
			out.add("screen", Screens.describe(ClientMc.screen()));
			out.addProperty("revision", Screens.revision());
			return out;
		});
	}

	/** Whether the request points at something on the screen. */
	private static boolean aimed(Args args) {
		return args.has("slot") || args.has("widget") || args.has("part") || args.has("xy");
	}

	private static double[] locate(Args args, Screen screen) {
		int ways = 0;
		for (String way : new String[] {"slot", "widget", "part", "xy"}) if (args.has(way)) ways++;
		if (ways != 1) throw Failure.badRequest("name one of slot, widget, part or xy");
		if (args.has("widget")) return Screens.widgetCentre(screen, args.integer("widget", 0, 100_000));
		if (args.has("part")) return Parts.centre(screen, args.string("part"));
		return locate(args, screen, "slot", "xy");
	}

	private static double[] locate(Args args, Screen screen, String slot, String xy) {
		if (args.has(slot) == args.has(xy)) throw Failure.badRequest("name one of " + slot + " or " + xy);
		if (args.has(slot)) return Screens.slotCentre(screen, args.integer(slot, 0, 100_000));
		double[] point = args.numbers(xy, 2, 0, 100_000);
		if (point[0] >= screen.width || point[1] >= screen.height) throw Failure.badRequest(xy + " is outside the " + screen.width + "x" + screen.height + " GUI");
		return point;
	}

	private static void point(Call call, long revision, double[] at) {
		ClientBridge.TICK.run(call, () -> {
			Screens.require(revision);
			Input.point(at[0], at[1]);
			return true;
		});
		// Widgets notice the pointer while drawing.
		Frames.next(call);
	}

	private static double[] pointAt(Call call, long revision) {
		double[] at = ClientBridge.TICK.run(call, () -> locate(call.args, Screens.require(revision)));
		point(call, revision, at);
		return at;
	}

	private static java.util.function.Consumer<JsonObject> at(double[] point) {
		return out -> {
			JsonArray xy = new JsonArray();
			xy.add(World.round(point[0]));
			xy.add(World.round(point[1]));
			out.add("at", xy);
		};
	}

	private static JsonObject hover(Call call) {
		double[] at = pointAt(call, call.args.revision());
		return screenResult(call, out -> {
			at(at).accept(out);
			Screen screen = ClientMc.screen();
			if (screen != null && call.args.has("xy")) out.add("on", Screens.under(screen, at[0], at[1]));
			if (Screens.tooltip() != null) out.add("tooltip", Screens.tooltip());
		});
	}

	private static InputConstants.Key button(Args args) {
		return Input.button(ClientMc.button(args.choice("button", Button.class, Button.LEFT).name().toLowerCase(java.util.Locale.ROOT)));
	}

	private static JsonObject click(Call call, Held held) {
		long revision = call.args.revision();
		InputConstants.Key button = button(call.args);
		boolean twice = call.args.flag("double", false);
		double[] at = pointAt(call, revision);
		JsonObject on = call.args.has("xy") ? ClientBridge.TICK.run(call, () -> Screens.under(Screens.require(revision), at[0], at[1])) : null;
		clickHere(call, held, revision, button, twice);
		return screenResult(call, out -> {
			at(at).accept(out);
			// Null means that nothing the game knows of is there.
			if (call.args.has("xy")) out.add("on", on);
		});
	}

	private static void clickHere(Call call, Held held, long revision, InputConstants.Key button, boolean twice) {
		ClientBridge.TICK.run(call, () -> {
			Screens.require(revision);
			Input.forgetLastClick();
			held.press(button);
			if (twice) {
				held.release(button);
				// A double click that replaced the screen must not land on the new one.
				if (Screens.revision() == revision) held.press(button);
			}
			return true;
		});
		ClientBridge.TICK.next(call, 1);
		ClientBridge.TICK.run(call, () -> {
			held.release(button);
			return true;
		});
	}

	private static JsonObject drag(Call call, Held held) {
		Args args = call.args;
		long revision = args.revision();
		InputConstants.Key button = button(args);
		record Path(double[] from, double[] to, boolean pickUp) {
		}
		Path path = ClientBridge.TICK.run(call, () -> {
			Screen screen = Screens.require(revision);
			boolean emptyCursor = screen instanceof AbstractContainerScreen<?> container && container.getMenu().getCarried().isEmpty();
			return new Path(locate(args, screen, "slot", "xy"), locate(args, screen, "to_slot", "to_xy"), args.has("slot") && args.has("to_slot") && emptyCursor);
		});
		point(call, revision, path.from);
		if (path.pickUp) {
			// In Minecraft pressing on a stack picks it up, and it stays on the cursor until the next click.
			clickHere(call, held, revision, button, false);
		} else {
			ClientBridge.TICK.run(call, () -> {
				Screens.require(revision);
				Input.forgetLastClick();
				held.press(button);
				return true;
			});
		}
		for (double part : new double[] {0.25, 0.5, 0.75, 1}) {
			point(call, revision, new double[] {path.from[0] + (path.to[0] - path.from[0]) * part, path.from[1] + (path.to[1] - path.from[1]) * part});
		}
		if (path.pickUp) {
			clickHere(call, held, revision, button(new Args(new JsonObject())), false);
		} else {
			ClientBridge.TICK.run(call, () -> {
				Screens.require(revision);
				held.release(button);
				return true;
			});
		}
		return screenResult(call, at(path.to));
	}

	private static JsonObject scroll(Call call) {
		Args args = call.args;
		double amount = args.number("amount", -100, 100);
		boolean onScreen = ClientBridge.TICK.run(call, () -> ClientMc.screen() != null);
		if (onScreen) {
			long revision = args.revision();
			if (aimed(args)) pointAt(call, revision);
			ClientBridge.TICK.run(call, () -> {
				Screens.require(revision);
				Input.scroll(amount);
				return true;
			});
			return screenResult(call, out -> {
			});
		}
		if (aimed(args)) throw new Failure("no_screen", "no screen is open");
		ClientBridge.TICK.run(call, () -> {
			free();
			Input.scroll(amount);
			return true;
		});
		ClientBridge.TICK.next(call, 1);
		return ClientBridge.TICK.run(call, () -> {
			JsonObject out = dispatched();
			out.addProperty("selected_slot", Mc.selectedSlot(ClientBridge.inWorld().player));
			return out;
		});
	}
}
