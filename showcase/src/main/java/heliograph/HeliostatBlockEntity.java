package heliograph;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/** Reflects daylight forward. */
public final class HeliostatBlockEntity extends EmitterBlockEntity {
	/** Lumens per tick in full daylight. */
	public static int output = 8;
	/** How much a clear night darkens the sky. Rain and dusk darken it less. */
	private static final int NIGHT = 11;

	public HeliostatBlockEntity(BlockPos pos, BlockState state) {
		super(Heliograph.HELIOSTAT_ENTITY, pos, state);
	}

	static void tick(Level level, BlockPos pos, BlockState state, HeliostatBlockEntity heliostat) {
		int lumens = heliostat.daylight(level);
		if (lumens > 0) heliostat.shine((ServerLevel) level, Light.WHITE, lumens);
		else heliostat.stopShining();
	}

	private int daylight(Level level) {
		int sun = NIGHT - level.getSkyDarken();
		if (sun <= 0 || !level.canSeeSky(this.worldPosition.above())) return 0;
		return Math.max(1, output * sun / NIGHT);
	}
}
