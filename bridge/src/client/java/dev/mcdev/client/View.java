package dev.mcdev.client;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import com.google.gson.JsonObject;
import dev.mcdev.Args;
import dev.mcdev.Call;
import dev.mcdev.Failure;
import dev.mcdev.Reads;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.gui.components.debug.DebugScreenEntry;
import net.minecraft.client.gui.components.debug.DebugScreenEntryStatus;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** A debug camera and overlays that end by themselves. The player never moves. Client thread only. */
public final class View {
	private static final int HIGHLIGHT_COLOUR = 0xFFFFD400;

	private interface Pose {
		void apply(Camera camera);
	}

	private record Overlay(DebugScreenEntryStatus before, long until) {
	}

	private static Pose pose;
	private static long poseUntil;
	private static CameraType cameraBefore;
	private static final Map<ResourceKey<DebugScreenEntry>, Overlay> OVERLAYS = new HashMap<>();
	/** Block positions and entity UUIDs, with when each ends. */
	private static final Map<Object, Long> HIGHLIGHTS = new HashMap<>();

	private View() {
	}

	// Hooks.

	/** Called each frame after the camera has followed the player. */
	public static void apply(Camera camera) {
		if (pose != null) pose.apply(camera);
		Minecraft minecraft = Minecraft.getInstance();
		if (HIGHLIGHTS.isEmpty() || minecraft.level == null) return;
		GizmoStyle style = GizmoStyle.stroke(HIGHLIGHT_COLOUR, 4);
		for (Object target : HIGHLIGHTS.keySet()) {
			AABB box = null;
			if (target instanceof BlockPos pos) box = new AABB(pos).inflate(0.01);
			else if (minecraft.level.getEntity((UUID) target) instanceof Entity entity) box = entity.getBoundingBox().inflate(0.05);
			if (box != null) Gizmos.cuboid(box, style).setAlwaysOnTop();
		}
	}

	static void tick() {
		long now = System.nanoTime();
		if (pose != null && now - poseUntil >= 0) endPose();
		HIGHLIGHTS.values().removeIf(until -> now - until >= 0);
		for (Iterator<Map.Entry<ResourceKey<DebugScreenEntry>, Overlay>> all = OVERLAYS.entrySet().iterator(); all.hasNext();) {
			Map.Entry<ResourceKey<DebugScreenEntry>, Overlay> entry = all.next();
			if (now - entry.getValue().until < 0) continue;
			Minecraft.getInstance().debugEntries.setStatus(entry.getKey(), entry.getValue().before);
			all.remove();
		}
	}

	static void reset() {
		endPose();
		HIGHLIGHTS.clear();
		OVERLAYS.forEach((entry, overlay) -> Minecraft.getInstance().debugEntries.setStatus(entry, overlay.before));
		OVERLAYS.clear();
	}

	private static void endPose() {
		pose = null;
		if (cameraBefore != null) Minecraft.getInstance().options.setCameraType(cameraBefore);
		cameraBefore = null;
	}

	// Requests.

	private static long until(Args args) {
		return System.nanoTime() + (long) (args.number("seconds", 0.05, 3600, 60) * 1e9);
	}

	private static JsonObject started(Call call, Supplier<JsonObject> body) {
		JsonObject out = ClientBridge.TICK.run(call, () -> {
			ClientBridge.inWorld();
			return body.get();
		});
		Frames.next(call);
		return out;
	}

	private static void begin(Pose next, long until) {
		Minecraft minecraft = Minecraft.getInstance();
		if (cameraBefore == null) cameraBefore = minecraft.options.getCameraType();
		// Draws the player and hides the hand and crosshair, which belong to the player's own view.
		minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK);
		pose = next;
		poseUntil = until;
	}

	static JsonObject pose(Call call) {
		Args args = call.args;
		double[] at = args.position("at");
		Vec3 position = new Vec3(at[0], at[1], at[2]);
		float yaw = (float) args.number("yaw", -360, 360), pitch = (float) args.number("pitch", -90, 90);
		long until = until(args);
		return started(call, () -> {
			begin(camera -> {
				camera.setRotation(yaw, pitch);
				camera.setPosition(position);
			}, until);
			JsonObject out = new JsonObject();
			out.addProperty("camera", "pose");
			out.add("at", Reads.vec(position));
			return out;
		});
	}

	static JsonObject orbit(Call call) {
		Args args = call.args;
		BlockPos pos = args.pos("pos");
		Vec3 centre = Vec3.atCenterOf(pos);
		double distance = args.number("distance", 0.5, 128, 5), speed = args.number("speed", -720, 720, 30);
		double yaw = args.number("yaw", -360, 360, 0);
		float pitch = (float) args.number("pitch", -90, 90, 25);
		long begun = System.nanoTime(), until = until(args);
		return started(call, () -> {
			begin(camera -> {
				camera.setRotation((float) (yaw + speed * (System.nanoTime() - begun) / 1e9) % 360, pitch);
				camera.setPosition(centre.subtract(new Vec3(camera.forwardVector()).scale(distance)));
			}, until);
			JsonObject out = new JsonObject();
			out.addProperty("camera", "orbit");
			out.add("pos", Reads.pos(pos));
			return out;
		});
	}

	static JsonObject resetCamera(Call call) {
		return started(call, () -> {
			endPose();
			JsonObject out = new JsonObject();
			out.addProperty("camera", "player");
			return out;
		});
	}

	static JsonObject overlay(Call call, boolean hitboxes) {
		boolean on = call.args.flag("on", true);
		long until = until(call.args);
		ResourceKey<DebugScreenEntry> entry = hitboxes ? DebugScreenEntries.ENTITY_HITBOXES : DebugScreenEntries.CHUNK_BORDERS;
		return started(call, () -> {
			var entries = Minecraft.getInstance().debugEntries;
			if (on) {
				Overlay old = OVERLAYS.get(entry);
				OVERLAYS.put(entry, new Overlay(old == null ? entries.getStatus(entry) : old.before, until));
				entries.setStatus(entry, DebugScreenEntryStatus.ALWAYS_ON);
			} else {
				OVERLAYS.remove(entry);
				entries.setStatus(entry, DebugScreenEntryStatus.NEVER);
			}
			JsonObject out = new JsonObject();
			out.addProperty(hitboxes ? "hitboxes" : "chunk_borders", on);
			return out;
		});
	}

	static JsonObject highlight(Call call) {
		Args args = call.args;
		if (args.has("pos") == args.has("uuid")) throw Failure.badRequest("highlight needs either pos or uuid");
		Object target = args.has("pos") ? args.pos("pos") : Reads.parseUuid(args.string("uuid"));
		long until = until(args);
		return started(call, () -> {
			if (target instanceof UUID uuid && Minecraft.getInstance().level.getEntity(uuid) == null) throw new Failure("not_found", "the client does not see entity " + uuid);
			if (HIGHLIGHTS.size() >= 256 && !HIGHLIGHTS.containsKey(target)) throw Failure.badRequest("too many highlights");
			HIGHLIGHTS.put(target, until);
			JsonObject out = new JsonObject();
			out.addProperty("highlights", HIGHLIGHTS.size());
			return out;
		});
	}

	static JsonObject clearHighlights(Call call) {
		return started(call, () -> {
			HIGHLIGHTS.clear();
			JsonObject out = new JsonObject();
			out.addProperty("highlights", 0);
			return out;
		});
	}
}
