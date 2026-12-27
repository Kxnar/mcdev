package dev.mcdev.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import com.google.gson.JsonObject;
import dev.mcdev.Args;
import dev.mcdev.Call;
import dev.mcdev.Failure;
import dev.mcdev.GameClock;
import dev.mcdev.Reads;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
//? if >=1.21.11 {
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
//?}

/** A debug camera and overlays that end by themselves. The player never moves. Client thread only. */
public final class View {
	private interface Pose {
		void apply(Camera camera);
	}

	private record Overlay(Object before, long until) {
	}

	/** Where the debug camera was last, to move on from there. */
	private record Placed(Vec3 position, double yaw, double pitch) {
	}

	private static Placed placed;
	private static String kind;
	private static Pose pose;
	private static long poseUntil;
	/** When a move to a pose is over. */
	private static long arrives;
	private static CameraType cameraBefore;
	/** By whether it is the hitboxes, or else the chunk borders. */
	private static final Map<Boolean, Overlay> OVERLAYS = new HashMap<>();
	/** Block positions and entity UUIDs, with when each ends. */
	private static final Map<Object, Long> HIGHLIGHTS = new HashMap<>();

	private View() {
	}

	// Hooks.

	/** Called each frame after the camera has followed the player. */
	public static void apply(Camera camera) {
		if (pose != null) pose.apply(camera);
		//? if >=1.21.11 {
		if (RenderOnDemand.moving()) return;
		GizmoStyle style = GizmoStyle.stroke(0xFFFFD400, 4);
		for (AABB box : highlighted()) Gizmos.cuboid(box, style).setAlwaysOnTop();
		//?}
	}

	//? if <1.21.11 {
	/*// Called where the game draws its own debug lines.
	public static void lines(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers, double x, double y, double z) {
		List<AABB> boxes = highlighted();
		if (boxes.isEmpty()) return;
		buffers.endLastBatch();
		var lines = net.minecraft.client.renderer.RenderType.lines();
		for (AABB box : boxes) net.minecraft.client.renderer.LevelRenderer.renderLineBox(pose, buffers.getBuffer(lines), box.move(-x, -y, -z), 1, 0.83F, 0, 1);
		// At the front of the depth range nothing can cover them.
		org.lwjgl.opengl.GL11.glDepthRange(0, 0);
		buffers.endBatch(lines);
		org.lwjgl.opengl.GL11.glDepthRange(0, 1);
	}
	*///?}

	private static List<AABB> highlighted() {
		Minecraft minecraft = Minecraft.getInstance();
		if (HIGHLIGHTS.isEmpty() || minecraft.level == null) return List.of();
		List<AABB> boxes = new ArrayList<>();
		for (Object target : HIGHLIGHTS.keySet()) {
			if (target instanceof BlockPos pos) boxes.add(new AABB(pos).inflate(0.01));
			else {
				Entity entity = Aim.look(minecraft, (UUID) target);
				if (entity != null) boxes.add(entity.getBoundingBox().inflate(0.05));
			}
		}
		return boxes;
	}

	static void tick() {
		long now = GameClock.nanos();
		if (pose != null && now - poseUntil >= 0) endPose();
		HIGHLIGHTS.values().removeIf(until -> now - until >= 0);
		for (Iterator<Map.Entry<Boolean, Overlay>> all = OVERLAYS.entrySet().iterator(); all.hasNext();) {
			Map.Entry<Boolean, Overlay> entry = all.next();
			if (now - entry.getValue().until < 0) continue;
			ClientMc.debugOverlay(entry.getKey(), entry.getValue().before);
			all.remove();
		}
	}

	static void reset() {
		endPose();
		HIGHLIGHTS.clear();
		OVERLAYS.forEach((entry, overlay) -> ClientMc.debugOverlay(entry, overlay.before));
		OVERLAYS.clear();
	}

	private static void endPose() {
		pose = null;
		placed = null;
		if (cameraBefore != null) Minecraft.getInstance().options.setCameraType(cameraBefore);
		cameraBefore = null;
	}

	/** Whether the camera is on its way to a pose. An orbit has no end to wait for, so it does not count. */
	static boolean travelling() {
		return pose != null && GameClock.nanos() - arrives < 0;
	}

	/** Which debug camera is in use, or null. */
	static String camera() {
		return pose == null ? null : kind;
	}

	/** Starts and stops gently. */
	static double eased(double part) {
		double inside = Math.max(0, Math.min(1, part));
		return inside * inside * (3 - 2 * inside);
	}

	private static void place(Camera camera, Placed next) {
		camera.setRotation((float) next.yaw, (float) next.pitch);
		camera.setPosition(next.position);
		placed = next;
	}

	// Requests.

	private static long until(Args args) {
		return GameClock.nanos() + (long) (args.number("seconds", 0.05, 3600, 60) * 1e9);
	}

	private static JsonObject started(Call call, Supplier<JsonObject> body) {
		JsonObject out = ClientBridge.TICK.run(call, () -> {
			ClientBridge.inWorld();
			return body.get();
		});
		Frames.next(call);
		return out;
	}

	private static void begin(String name, Pose next, long until) {
		Minecraft minecraft = Minecraft.getInstance();
		kind = name;
		if (cameraBefore == null) cameraBefore = minecraft.options.getCameraType();
		// Draws the player and hides the hand and crosshair, which belong to the player's own view.
		minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK);
		pose = next;
		poseUntil = until;
		arrives = GameClock.nanos();
	}

	static JsonObject pose(Call call) {
		Args args = call.args;
		double[] at = args.position("at");
		Vec3 position = new Vec3(at[0], at[1], at[2]);
		float yaw = (float) args.number("yaw", -360, 360), pitch = (float) args.number("pitch", -90, 90);
		double over = args.number("over", 0, 600, 0);
		if (over == 0) return pose(call, position, yaw, pitch, over);
		// What is in view now is complete before the move begins, and every frame of the move is drawn.
		// A picture on the way then shows the way, however long terrain takes to build.
		try (RenderOnDemand.Hold hold = RenderOnDemand.hold(call)) {
			return pose(call, position, yaw, pitch, over);
		}
	}

	private static JsonObject pose(Call call, Vec3 position, float yaw, float pitch, double over) {
		long begun = GameClock.nanos(), until = until(call.args) + (long) (over * 1e9);
		return started(call, () -> {
			var player = Minecraft.getInstance().player;
			Placed from = placed != null ? placed : new Placed(player.getEyePosition(), player.getYRot(), player.getXRot());
			begin("pose", camera -> {
				double part = over == 0 ? 1 : eased((GameClock.nanos() - begun) / 1e9 / over);
				place(camera, new Placed(from.position.lerp(position, part), from.yaw + net.minecraft.util.Mth.wrapDegrees(yaw - from.yaw) * part, from.pitch + (pitch - from.pitch) * part));
			}, until);
			arrives = begun + (long) (over * 1e9);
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
		long begun = GameClock.nanos(), until = until(args);
		return started(call, () -> {
			begin("orbit", camera -> {
				double turned = (yaw + speed * (GameClock.nanos() - begun) / 1e9) % 360;
				camera.setRotation((float) turned, pitch);
				place(camera, new Placed(centre.subtract(ClientMc.forward(camera).scale(distance)), turned, pitch));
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
		return started(call, () -> {
			if (on) {
				Overlay old = OVERLAYS.get(hitboxes);
				OVERLAYS.put(hitboxes, new Overlay(old == null ? ClientMc.debugOverlay(hitboxes) : old.before, until));
			} else {
				OVERLAYS.remove(hitboxes);
			}
			ClientMc.debugOverlay(hitboxes, ClientMc.debugState(on));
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
			if (target instanceof UUID uuid && Aim.look(Minecraft.getInstance(), uuid) == null) throw new Failure("not_found", "the client does not see entity " + uuid);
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
