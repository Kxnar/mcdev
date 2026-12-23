package heliograph;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/** Smelts with light instead of fuel. The colour of the light sets the speed and the cost. */
public final class KilnBlockEntity extends BaseContainerBlockEntity implements LightAcceptor, WorldlyContainer {
	public static final int INPUT = 0, OUTPUT = 1, SLOTS = 2;
	public static final int CAPACITY = 1600;
	private static final int[] INPUT_ONLY = {INPUT}, OUTPUT_ONLY = {OUTPUT};
	private static final int SYNC_EVERY = 10;

	private final RecipeManager.CachedCheck<SingleRecipeInput, SmeltingRecipe> recipes = RecipeManager.createCheck(RecipeType.SMELTING);
	private NonNullList<ItemStack> items = NonNullList.withSize(SLOTS, ItemStack.EMPTY);
	private int stored, progress, total;
	private Light light = Light.WHITE;
	private RedstoneMode mode = RedstoneMode.ALWAYS;
	private boolean unsent;

	final ContainerData data = new ContainerData() {
		@Override
		public int get(int index) {
			return switch (index) {
				case KilnMenu.STORED -> KilnBlockEntity.this.stored;
				case KilnMenu.PROGRESS -> KilnBlockEntity.this.progress;
				case KilnMenu.TOTAL -> KilnBlockEntity.this.total;
				case KilnMenu.LIGHT -> KilnBlockEntity.this.light.ordinal();
				case KilnMenu.MODE -> KilnBlockEntity.this.mode.ordinal();
				default -> 0;
			};
		}

		@Override
		public void set(int index, int value) {
			if (index != KilnMenu.MODE) return;
			KilnBlockEntity.this.mode = RedstoneMode.at(value);
			KilnBlockEntity.this.setChanged();
		}

		@Override
		public int getCount() {
			return KilnMenu.DATA;
		}
	};

	public KilnBlockEntity(BlockPos pos, BlockState state) {
		super(Heliograph.KILN_ENTITY, pos, state);
	}

	public int stored() {
		return this.stored;
	}

	public Light light() {
		return this.light;
	}

	@Override
	public int accept(Light light, int lumens) {
		int taken = Math.min(lumens, CAPACITY - this.stored);
		if (taken == 0 && light == this.light) return 0;
		this.stored += taken;
		this.light = light;
		this.changed();
		return taken;
	}

	private void changed() {
		this.unsent = true;
		this.setChanged();
	}

	static void tick(Level level, BlockPos pos, BlockState state, KilnBlockEntity kiln) {
		boolean working = kiln.work((ServerLevel) level);
		if (state.getValue(BlockStateProperties.LIT) != working) level.setBlockAndUpdate(pos, state.setValue(BlockStateProperties.LIT, working));
		if (kiln.unsent && level.getGameTime() % SYNC_EVERY == 0) {
			kiln.unsent = false;
			level.sendBlockUpdated(pos, kiln.getBlockState(), kiln.getBlockState(), Block.UPDATE_CLIENTS);
		}
	}

	private boolean work(ServerLevel level) {
		ItemStack input = this.items.get(INPUT);
		SmeltingRecipe recipe = input.isEmpty() ? null : this.recipes.getRecipeFor(new SingleRecipeInput(input), level).map(found -> found.value()).orElse(null);
		ItemStack result = recipe == null ? ItemStack.EMPTY : recipe.assemble(new SingleRecipeInput(input));
		if (result.isEmpty() || !this.fits(result)) {
			if (this.progress != 0) {
				this.progress = 0;
				this.changed();
			}
			return false;
		}
		this.total = recipe.cookingTime();
		if (!this.mode.allows(level.hasNeighborSignal(this.worldPosition)) || this.stored < this.light.cost) return false;
		this.stored -= this.light.cost;
		this.progress += this.light.speed;
		if (this.progress >= this.total) {
			this.progress = 0;
			ItemStack output = this.items.get(OUTPUT);
			if (output.isEmpty()) this.items.set(OUTPUT, result.copy());
			else output.grow(result.getCount());
			input.shrink(1);
		}
		this.changed();
		return true;
	}

	private boolean fits(ItemStack result) {
		ItemStack output = this.items.get(OUTPUT);
		if (output.isEmpty()) return true;
		return ItemStack.isSameItemSameComponents(output, result) && output.getCount() + result.getCount() <= Math.min(this.getMaxStackSize(), output.getMaxStackSize());
	}

	// Container.

	@Override
	protected Component getDefaultName() {
		return Component.translatable("container.heliograph.kiln");
	}

	@Override
	protected NonNullList<ItemStack> getItems() {
		return this.items;
	}

	@Override
	protected void setItems(NonNullList<ItemStack> items) {
		this.items = items;
	}

	@Override
	public void setItem(int slot, ItemStack stack) {
		if (slot == INPUT && !ItemStack.isSameItemSameComponents(this.items.get(INPUT), stack)) this.progress = 0;
		super.setItem(slot, stack);
	}

	@Override
	public int getContainerSize() {
		return SLOTS;
	}

	@Override
	public boolean canPlaceItem(int slot, ItemStack stack) {
		return slot == INPUT;
	}

	@Override
	public int[] getSlotsForFace(Direction face) {
		return face == Direction.DOWN ? OUTPUT_ONLY : INPUT_ONLY;
	}

	@Override
	public boolean canPlaceItemThroughFace(int slot, ItemStack stack, @Nullable Direction face) {
		return this.canPlaceItem(slot, stack);
	}

	@Override
	public boolean canTakeItemThroughFace(int slot, ItemStack stack, Direction face) {
		return slot == OUTPUT;
	}

	@Override
	protected AbstractContainerMenu createMenu(int id, Inventory inventory) {
		return new KilnMenu(id, inventory, this, this.data);
	}

	// Saving and sending.

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		ContainerHelper.saveAllItems(output, this.items);
		output.putInt("stored", this.stored);
		output.putInt("progress", this.progress);
		output.putInt("total", this.total);
		output.putInt("light", this.light.ordinal());
		output.putInt("mode", this.mode.ordinal());
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		this.items = NonNullList.withSize(SLOTS, ItemStack.EMPTY);
		ContainerHelper.loadAllItems(input, this.items);
		this.stored = Math.clamp(input.getIntOr("stored", 0), 0, CAPACITY);
		this.progress = input.getIntOr("progress", 0);
		this.total = input.getIntOr("total", 0);
		this.light = Light.at(input.getIntOr("light", 0));
		this.mode = RedstoneMode.at(input.getIntOr("mode", 0));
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
