package heliograph;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderGetter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/** Shines a straight beam out of its front. The server decides where it ends, and clients draw it. */
public abstract class EmitterBlockEntity extends BlockEntity {
	public static final int RANGE = 16;
	private static final int OFF = -1;
	/** How thick clients draw beams. */
	public static float beamWidth = 1;

	private int beam = OFF;
	private Light light = Light.WHITE;

	protected EmitterBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
		super(type, pos, state);
	}

	public Direction facing() {
		return this.getBlockState().getValue(BlockStateProperties.HORIZONTAL_FACING);
	}

	public boolean shining() {
		return this.beam != OFF;
	}

	/** Open blocks between this one and whatever the beam hits. */
	public int beam() {
		return this.beam;
	}

	public Light light() {
		return this.light;
	}

	/** Shines at whatever is in front and returns how much light it took. */
	protected int shine(ServerLevel level, Light light, int lumens) {
		BlockPos.MutableBlockPos at = this.worldPosition.mutable();
		int open = 0;
		LightAcceptor target = null;
		while (open < RANGE) {
			at.move(this.facing());
			if (!level.isLoaded(at)) break;
			BlockState state = level.getBlockState(at);
			if (!state.isAir() && !state.getCollisionShape(level, at).isEmpty()) {
				target = LightAcceptor.at(level, at);
				break;
			}
			open++;
		}
		this.show(open, light);
		return target == null ? 0 : target.accept(light, lumens);
	}

	protected void stopShining() {
		this.show(OFF, this.light);
	}

	private void show(int beam, Light light) {
		if (this.beam == beam && this.light == light) return;
		this.beam = beam;
		this.light = light;
		this.sync();
	}

	protected void sync() {
		this.setChanged();
		if (this.level != null) this.level.sendBlockUpdated(this.worldPosition, this.getBlockState(), this.getBlockState(), Block.UPDATE_CLIENTS);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putInt("beam", this.beam);
		output.putInt("light", this.light.ordinal());
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		this.beam = input.getIntOr("beam", OFF);
		this.light = Light.at(input.getIntOr("light", 0));
	}

	@Override
	public Packet<ClientGamePacketListener> getUpdatePacket() {
		return ClientboundBlockEntityDataPacket.create(this);
	}

	@Override
	public CompoundTag getUpdateTag(HolderGetter.Provider registries) {
		return this.saveCustomOnly(registries);
	}
}
