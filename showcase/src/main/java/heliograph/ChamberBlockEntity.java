package heliograph;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Stores light and shines it out through a coloured lens. It works once the 3x3x3 behind the lens is
 * complete: frame along the edges and corners, glass in the middle of the other faces, nothing inside.
 */
public final class ChamberBlockEntity extends EmitterBlockEntity implements LightAcceptor {
	public static final int CAPACITY = 16_000;
	/** Lumens per tick the lens lets out. */
	public static final int RATE = 24;
	private static final int CHECK_EVERY = 10, SYNC_STEPS = 32;

	private int stored;
	private Light lens = Light.AMBER;
	private int missing;
	private boolean checked;
	private @Nullable BlockPos firstMissing;

	public ChamberBlockEntity(BlockPos pos, BlockState state) {
		super(Heliograph.CHAMBER_ENTITY, pos, state);
	}

	public boolean formed() {
		return this.getBlockState().getValue(ChamberBlock.FORMED);
	}

	public int stored() {
		return this.stored;
	}

	/** How many blocks the structure still lacks. */
	public int missing() {
		return this.missing;
	}

	public Light lens() {
		return this.lens;
	}

	static void tick(Level level, BlockPos pos, BlockState state, ChamberBlockEntity chamber) {
		if (!chamber.checked || level.getGameTime() % CHECK_EVERY == 0) chamber.check((ServerLevel) level);
		if (!chamber.formed() || chamber.stored == 0) {
			chamber.stopShining();
			return;
		}
		int taken = chamber.shine((ServerLevel) level, chamber.lens, Math.min(chamber.stored, RATE));
		if (taken > 0) chamber.store(chamber.stored - taken);
	}

	@Override
	public int accept(Light light, int lumens) {
		if (!this.formed()) return 0;
		int taken = Math.min(lumens, CAPACITY - this.stored);
		if (taken > 0) this.store(this.stored + taken);
		return taken;
	}

	/** Clients only need to know roughly how full it is. */
	private void store(int lumens) {
		boolean visible = lumens * SYNC_STEPS / CAPACITY != this.stored * SYNC_STEPS / CAPACITY || lumens == 0 != (this.stored == 0);
		this.stored = lumens;
		if (visible) this.sync();
		else this.setChanged();
	}

	/** Changes the lens, or says what the chamber still needs. */
	Component use() {
		if (this.formed()) {
			this.lens = this.lens.nextLens();
			this.sync();
			return Component.translatable("message.heliograph.lens", this.lens.text());
		}
		if (this.firstMissing == null) return Component.translatable("message.heliograph.checking");
		return Component.translatable("message.heliograph.missing", this.missing, this.firstMissing.toShortString());
	}

	// The structure.

	private static BlockPos centre(BlockPos lens, Direction facing) {
		return lens.relative(facing.getOpposite());
	}

	private static Iterable<BlockPos> cube(BlockPos centre) {
		return BlockPos.betweenClosed(centre.offset(-1, -1, -1), centre.offset(1, 1, 1));
	}

	/** What a part becomes at this offset from the middle: panes face outward, and bars run along the edges. */
	private static ChamberPart.Shape shape(BlockPos offset) {
		int out = Math.abs(offset.getX()) + Math.abs(offset.getY()) + Math.abs(offset.getZ());
		if (out == 3) return ChamberPart.Shape.CORNER;
		for (Direction.Axis axis : Direction.Axis.values()) if (offset.get(axis) != 0 == (out == 1)) return ChamberPart.Shape.along(axis);
		throw new IllegalArgumentException("nothing goes in the middle");
	}

	/** Which block belongs here, null for the empty middle. */
	private static @Nullable Block expected(BlockPos centre, BlockPos pos) {
		return switch (centre.distManhattan(pos)) {
			case 0 -> null;
			case 1 -> Heliograph.CHAMBER_GLASS;
			default -> Heliograph.CHAMBER_FRAME;
		};
	}

	private void check(ServerLevel level) {
		BlockPos centre = centre(this.worldPosition, this.facing());
		int missing = 0;
		BlockPos first = null;
		for (BlockPos pos : cube(centre)) {
			if (pos.equals(this.worldPosition)) continue;
			// Keep the last answer while part of it is not loaded.
			if (!level.isLoaded(pos)) return;
			BlockState state = level.getBlockState(pos);
			Block expected = expected(centre, pos);
			if (expected == null ? state.isAir() : state.is(expected)) continue;
			if (missing++ == 0) first = pos.immutable();
		}
		if (missing != this.missing) {
			this.missing = missing;
			this.sync();
		}
		this.firstMissing = first;
		this.checked = true;
		boolean formed = missing == 0;
		if (formed == this.formed()) return;
		level.setBlockAndUpdate(this.worldPosition, this.getBlockState().setValue(ChamberBlock.FORMED, formed));
		mark(level, this.worldPosition, this.facing(), formed);
	}

	/** Changes how the parts of a chamber look. */
	static void mark(ServerLevel level, BlockPos lens, Direction facing, boolean formed) {
		BlockPos centre = centre(lens, facing);
		for (BlockPos pos : cube(centre)) {
			BlockState state = level.getBlockState(pos);
			if (pos.equals(lens) || !(state.is(Heliograph.CHAMBER_FRAME) || state.is(Heliograph.CHAMBER_GLASS))) continue;
			ChamberPart.Shape shape = formed ? shape(pos.subtract(centre)) : ChamberPart.Shape.PLAIN;
			if (state.getValue(ChamberPart.SHAPE) != shape) level.setBlock(pos, state.setValue(ChamberPart.SHAPE, shape), Block.UPDATE_CLIENTS);
		}
	}

	/** The finished chamber this block is part of. */
	public static @Nullable ChamberBlockEntity around(Level level, BlockPos part) {
		for (BlockPos pos : BlockPos.betweenClosed(part.offset(-2, -2, -2), part.offset(2, 2, 2))) {
			if (!level.isLoaded(pos) || !level.getBlockState(pos).is(Heliograph.CHAMBER)) continue;
			if (!(level.getBlockEntity(pos) instanceof ChamberBlockEntity chamber) || !chamber.formed()) continue;
			BlockPos offset = part.subtract(centre(pos, chamber.facing()));
			if (Math.max(Math.abs(offset.getX()), Math.max(Math.abs(offset.getY()), Math.abs(offset.getZ()))) <= 1) return chamber;
		}
		return null;
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putInt("stored", this.stored);
		output.putInt("lens", this.lens.ordinal());
		output.putInt("missing", this.missing);
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		this.stored = Math.clamp(input.getIntOr("stored", 0), 0, CAPACITY);
		this.lens = Light.at(input.getIntOr("lens", Light.AMBER.ordinal()));
		this.missing = input.getIntOr("missing", 0);
	}
}
