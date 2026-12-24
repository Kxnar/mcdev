package dev.mcdev.client;

import java.util.UUID;
import java.util.function.Predicate;

import dev.mcdev.Failure;
import dev.mcdev.Reads;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

/** Turns the player to face something it can really reach and see. Client thread only. */
final class Aim {
	private static final double[] SAMPLES = {0.5, 0.25, 0.75, 0.05, 0.95};
	private static final double DEGREES_PER_UNIT = 0.15;

	private Aim() {
	}

	static void turn(LocalPlayer player, double yaw, double pitch) {
		double right = Mth.wrapDegrees(yaw - player.getYRot()), down = Math.max(-90, Math.min(90, pitch)) - player.getXRot();
		player.turn(right / DEGREES_PER_UNIT, down / DEGREES_PER_UNIT);
	}

	static void at(LocalPlayer player, Vec3 point) {
		Vec3 way = point.subtract(player.getEyePosition());
		double flat = Math.sqrt(way.x * way.x + way.z * way.z);
		if (flat < 1e-6) turn(player, player.getYRot(), way.y > 0 ? -90 : 90);
		else turn(player, Math.toDegrees(Math.atan2(way.z, way.x)) - 90, -Math.toDegrees(Math.atan2(way.y, flat)));
	}

	static Predicate<HitResult> onBlock(BlockPos pos, Direction face) {
		return hit -> hit instanceof BlockHitResult block && block.getType() == HitResult.Type.BLOCK && block.getBlockPos().equals(pos) && (face == null || block.getDirection() == face);
	}

	static Predicate<HitResult> onEntity(UUID uuid) {
		return hit -> hit instanceof EntityHitResult entity && entity.getEntity().getUUID().equals(uuid);
	}

	/** A point on the block the player can see within reach, or null. */
	private static Vec3 visible(Minecraft minecraft, BlockPos pos, Direction face) {
		LocalPlayer player = minecraft.player;
		Vec3 eye = player.getEyePosition();
		double range = ClientMc.blockReach(player);
		BlockState state = minecraft.level.getBlockState(pos);
		for (AABB local : state.getShape(minecraft.level, pos, CollisionContext.of(player)).toAabbs()) {
			AABB box = local.move(pos);
			for (Direction side : face == null ? Direction.values() : new Direction[] {face}) {
				for (double u : SAMPLES) {
					for (double v : SAMPLES) {
						Vec3 point = onFace(box, side, u, v);
						Vec3 way = point.subtract(eye);
						if (way.x * side.getStepX() + way.y * side.getStepY() + way.z * side.getStepZ() >= 0) continue;
						Vec3 end = eye.add(way.normalize().scale(range));
						BlockHitResult hit = minecraft.level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
						if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos) && hit.getDirection() == side) return point;
					}
				}
			}
		}
		return null;
	}

	private static Vec3 onFace(AABB box, Direction side, double u, double v) {
		double x = Mth.lerp(u, box.minX, box.maxX), y = Mth.lerp(u, box.minY, box.maxY), z = Mth.lerp(v, box.minZ, box.maxZ);
		return switch (side) {
			case UP -> new Vec3(x, box.maxY, z);
			case DOWN -> new Vec3(x, box.minY, z);
			case NORTH -> new Vec3(Mth.lerp(v, box.minX, box.maxX), y, box.minZ);
			case SOUTH -> new Vec3(Mth.lerp(v, box.minX, box.maxX), y, box.maxZ);
			case WEST -> new Vec3(box.minX, y, z);
			case EAST -> new Vec3(box.maxX, y, z);
		};
	}

	private static Failure unreachable(Minecraft minecraft, BlockPos pos, String what) {
		double distance = Math.sqrt(new AABB(pos).distanceToSqr(minecraft.player.getEyePosition()));
		double range = ClientMc.blockReach(minecraft.player);
		if (distance > range) return new Failure("out_of_reach", String.format(java.util.Locale.ROOT, "%s is %.1f blocks away and the reach is %.1f", pos.toShortString(), distance, range));
		return new Failure("not_visible", what);
	}

	/** Faces the block and returns the check that the crosshair is still on it. */
	static Predicate<HitResult> block(Minecraft minecraft, BlockPos pos, Direction face) {
		if (minecraft.level.getBlockState(pos).getShape(minecraft.level, pos, CollisionContext.of(minecraft.player)).isEmpty()) {
			throw new Failure("nothing_there", "nothing at " + pos.toShortString() + " can be aimed at");
		}
		Vec3 point = visible(minecraft, pos, face);
		if (point == null) throw unreachable(minecraft, pos, "no " + (face == null ? "" : face.getName() + " ") + "face of " + pos.toShortString() + " is visible from here");
		at(minecraft.player, point);
		return checked(minecraft, onBlock(pos, face));
	}

	/** Faces a neighbour so that using a block item fills pos. */
	static Predicate<HitResult> support(Minecraft minecraft, BlockPos pos, Direction face) {
		if (!minecraft.level.getBlockState(pos).canBeReplaced()) throw new Failure("occupied", pos.toShortString() + " already holds " + Reads.block(minecraft.level, pos).get("state").getAsString());
		Direction[] sides = {Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, Direction.DOWN};
		for (Direction side : face == null ? sides : new Direction[] {face}) {
			BlockPos neighbour = pos.relative(side.getOpposite());
			Vec3 point = visible(minecraft, neighbour, side);
			if (point == null) continue;
			at(minecraft.player, point);
			return checked(minecraft, onBlock(neighbour, side));
		}
		throw unreachable(minecraft, pos, "no neighbouring face to place against at " + pos.toShortString() + " is visible from here");
	}

	/** The entity, or null when the client does not see it. */
	static Entity look(Minecraft minecraft, UUID uuid) {
		//? if >=1.21.11 {
		return minecraft.level.getEntity(uuid);
		//?} else {
		/*for (Entity entity : minecraft.level.entitiesForRendering()) if (entity.getUUID().equals(uuid)) return entity;
		return null;
		*///?}
	}

	static Entity find(Minecraft minecraft, UUID uuid) {
		Entity entity = look(minecraft, uuid);
		if (entity == null) throw new Failure("not_found", "the client does not see entity " + uuid);
		return entity;
	}

	static Predicate<HitResult> entity(Minecraft minecraft, UUID uuid) {
		Entity entity = find(minecraft, uuid);
		if (!ClientMc.canReach(minecraft.player, entity)) throw new Failure("out_of_reach", uuid + " is out of reach");
		AABB box = entity.getBoundingBox();
		for (double height : SAMPLES) {
			at(minecraft.player, new Vec3(entity.getX(), Mth.lerp(height, box.minY, box.maxY), entity.getZ()));
			ClientMc.pick();
			if (onEntity(uuid).test(minecraft.hitResult)) return onEntity(uuid);
		}
		throw new Failure("not_visible", uuid + " is not visible from here");
	}

	private static Predicate<HitResult> checked(Minecraft minecraft, Predicate<HitResult> expected) {
		ClientMc.pick();
		if (!expected.test(minecraft.hitResult)) throw new Failure("not_visible", "something else is under the crosshair: " + Observe.hit(minecraft.hitResult));
		return expected;
	}
}
