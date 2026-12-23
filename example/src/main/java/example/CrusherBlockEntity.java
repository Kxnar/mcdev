package example;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

public final class CrusherBlockEntity extends BlockEntity {
	public static int speed = 20;
	private int worked;

	public CrusherBlockEntity(BlockPos pos, BlockState state) {
		super(Example.CRUSHER_ENTITY, pos, state);
	}

	static void tick(Level level, BlockPos pos, BlockState state, CrusherBlockEntity crusher) {
		crusher.worked++;
		crusher.setChanged();
		if (crusher.worked % speed == 0) level.setBlockAndUpdate(pos, state.cycle(BlockStateProperties.POWERED));
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putInt("worked", this.worked);
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		this.worked = input.getIntOr("worked", 0);
	}
}
