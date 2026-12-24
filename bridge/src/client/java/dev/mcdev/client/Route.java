package dev.mcdev.client;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

import dev.mcdev.Failure;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Finds a way to walk to a block with A*: steps, one block jumps and drops of up to three blocks, clear
 * of fluids and harmful blocks. It sees what the client sees. Client thread only, in slices.
 */
final class Route {
	/** A place to stand: the block the feet are in and their exact height. */
	record Step(int x, int z, double height) {
		Vec3 point() {
			return new Vec3(this.x + 0.5, this.height, this.z + 0.5);
		}
	}

	private static final class Node {
		final int x, y, z;
		final double height;
		double cost = Double.MAX_VALUE;
		Node from;
		boolean closed;

		Node(int x, int y, int z, double height) {
			this.x = x;
			this.y = y;
			this.z = z;
			this.height = height;
		}
	}

	private record Open(Node node, double cost, double estimate) {
	}

	private static final int LIMIT = 20_000;
	/** Heights the game steps up by itself, jumps, and drops without harm. */
	private static final double STEP = 0.6, JUMP = 1.2, DROP = 3;
	private static final Set<Block> HARMFUL = Set.of(Blocks.FIRE, Blocks.SOUL_FIRE, Blocks.MAGMA_BLOCK, Blocks.CACTUS, Blocks.SWEET_BERRY_BUSH,
			Blocks.POWDER_SNOW, Blocks.WITHER_ROSE, Blocks.CAMPFIRE, Blocks.SOUL_CAMPFIRE, Blocks.COBWEB);

	private final ClientLevel level;
	private final LocalPlayer player;
	private final BlockPos goal;
	private final Map<Long, Node> places = new HashMap<>();
	private final PriorityQueue<Open> open = new PriorityQueue<>((a, b) -> Double.compare(a.estimate, b.estimate));
	private int visited;
	private Node end;

	Route(ClientLevel level, LocalPlayer player, BlockPos goal) {
		this.level = level;
		this.player = player;
		this.goal = goal;
		if (!level.getChunkSource().hasChunk(goal.getX() >> 4, goal.getZ() >> 4)) throw new Failure("not_loaded", "the client has not loaded " + goal.toShortString() + ", go there in shorter stages");
		if (this.goalPlace() == null) throw new Failure("no_path", "nobody can stand at " + goal.toShortString());
		Node start = this.start();
		if (start == null) throw new Failure("no_path", "the player is not standing on solid ground");
		start.cost = 0;
		this.open.add(new Open(start, 0, this.left(start)));
	}

	private Node goalPlace() {
		for (int up : new int[] {0, 1, -1}) {
			Node node = this.place(this.goal.getX(), this.goal.getY() + up, this.goal.getZ());
			if (node != null && Math.abs(node.height - this.goal.getY()) < 1) return node;
		}
		return null;
	}

	/** The nearest place around the feet, because the player may stand on the edge of a block. */
	private Node start() {
		Vec3 at = this.player.position();
		BlockPos feet = BlockPos.containing(at);
		Node best = null;
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				for (int dy = -1; dy <= 1; dy++) {
					Node node = this.place(feet.getX() + dx, feet.getY() + dy, feet.getZ() + dz);
					if (node == null || Math.abs(node.height - at.y) > STEP) continue;
					if (best == null || point(node).distanceToSqr(at) < point(best).distanceToSqr(at)) best = node;
				}
			}
		}
		return best;
	}

	private static Vec3 point(Node node) {
		return new Vec3(node.x + 0.5, node.height, node.z + 0.5);
	}

	/** Searches for this long. True once the way is known. */
	boolean search(long nanos) {
		long until = System.nanoTime() + nanos;
		while (System.nanoTime() < until) {
			Open next = this.open.poll();
			if (next == null) throw new Failure("no_path", "there is no way to walk to " + this.goal.toShortString());
			Node node = next.node;
			if (node.closed) continue;
			node.closed = true;
			if (node.x == this.goal.getX() && node.z == this.goal.getZ() && Math.abs(node.height - this.goal.getY()) < 1) {
				this.end = node;
				return true;
			}
			if (++this.visited > LIMIT) throw new Failure("no_path", "no way to " + this.goal.toShortString() + " was found among the nearest " + LIMIT + " places");
			for (int dx = -1; dx <= 1; dx++) {
				for (int dz = -1; dz <= 1; dz++) {
					if (dx != 0 || dz != 0) this.expand(node, dx, dz);
				}
			}
		}
		return false;
	}

	private void expand(Node from, int dx, int dz) {
		boolean diagonal = dx != 0 && dz != 0;
		for (int dy = 2; dy >= -4; dy--) {
			Node to = this.place(from.x + dx, from.y + dy, from.z + dz);
			if (to == null || to.closed) continue;
			double rise = to.height - from.height;
			if (rise > JUMP || rise < -DROP || diagonal && Math.abs(rise) > STEP) continue;
			double cost = from.cost + (diagonal ? Math.sqrt(2) : 1) + (rise > STEP ? 0.6 : 0) + (rise < -STEP ? 0.3 * -rise : 0);
			if (cost >= to.cost || !this.passable(from, to)) continue;
			to.cost = cost;
			to.from = from;
			this.open.add(new Open(to, cost, cost + this.left(to)));
		}
	}

	private double left(Node node) {
		int dx = Math.abs(node.x - this.goal.getX()), dz = Math.abs(node.z - this.goal.getZ());
		return Math.max(dx, dz) + (Math.sqrt(2) - 1) * Math.min(dx, dz);
	}

	private static AABB body(double x, double y, double z) {
		return new AABB(x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3).deflate(1e-4);
	}

	/** Up first and then across, or across and then down. */
	private boolean passable(Node from, Node to) {
		double high = Math.max(from.height, to.height);
		AABB leave = body(from.x + 0.5, high, from.z + 0.5), arrive = body(to.x + 0.5, high, to.z + 0.5);
		if (!this.level.noCollision(this.player, leave.minmax(arrive))) return false;
		if (from.height < high && !this.level.noCollision(this.player, leave.minmax(body(from.x + 0.5, from.height, from.z + 0.5)))) return false;
		return to.height >= high || this.level.noCollision(this.player, arrive.minmax(body(to.x + 0.5, to.height, to.z + 0.5)));
	}

	/** Where someone in this block would stand, or null. */
	private Node place(int x, int y, int z) {
		return this.places.computeIfAbsent(BlockPos.asLong(x, y, z), key -> {
			double height = this.height(x, y, z);
			return Double.isNaN(height) ? null : new Node(x, y, z, height);
		});
	}

	private double height(int x, int y, int z) {
		if (!this.level.getChunkSource().hasChunk(x >> 4, z >> 4)) return Double.NaN;
		BlockPos pos = new BlockPos(x, y, z);
		double height = this.top(pos);
		if (Double.isNaN(height)) {
			height = this.top(pos.below()) - 1;
			if (Double.isNaN(height) || height < 0 || this.harmful(pos.below())) return Double.NaN;
		}
		if (height >= 1 || this.harmful(pos) || this.harmful(pos.above())) return Double.NaN;
		height += y;
		return this.level.noCollision(this.player, body(x + 0.5, height, z + 0.5)) ? height : Double.NaN;
	}

	private double top(BlockPos pos) {
		VoxelShape shape = this.level.getBlockState(pos).getCollisionShape(this.level, pos, CollisionContext.of(this.player));
		return shape.isEmpty() ? Double.NaN : shape.max(Direction.Axis.Y);
	}

	private boolean harmful(BlockPos pos) {
		BlockState state = this.level.getBlockState(pos);
		return !state.getFluidState().isEmpty() || HARMFUL.contains(state.getBlock());
	}

	List<Step> steps() {
		ArrayDeque<Step> steps = new ArrayDeque<>();
		for (Node node = this.end; node != null; node = node.from) steps.addFirst(new Step(node.x, node.z, node.height));
		return List.copyOf(steps);
	}
}
