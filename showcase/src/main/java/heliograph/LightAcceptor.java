package heliograph;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/** Something a beam can fill. */
public interface LightAcceptor {
	/** Takes up to this many lumens and returns how many it took. */
	int accept(Light light, int lumens);

	static @Nullable LightAcceptor at(Level level, BlockPos pos) {
		if (level.getBlockEntity(pos) instanceof LightAcceptor acceptor) return acceptor;
		// Any part of a finished chamber takes light for the whole.
		return level.getBlockState(pos).getBlock() instanceof ChamberPart ? ChamberBlockEntity.around(level, pos) : null;
	}
}
