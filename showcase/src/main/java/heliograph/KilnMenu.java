package heliograph;

import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

public final class KilnMenu extends AbstractContainerMenu {
	static final int STORED = 0, PROGRESS = 1, TOTAL = 2, LIGHT = 3, MODE = 4, DATA = 5;
	private static final int PLAYER_SLOTS = KilnBlockEntity.SLOTS, END = PLAYER_SLOTS + 36;

	private final Container container;
	private final ContainerData data;

	/** On the client, filled in by the server. */
	public KilnMenu(int id, Inventory inventory) {
		this(id, inventory, new SimpleContainer(KilnBlockEntity.SLOTS), new SimpleContainerData(DATA));
	}

	KilnMenu(int id, Inventory inventory, Container container, ContainerData data) {
		super(Heliograph.KILN_MENU, id);
		checkContainerSize(container, KilnBlockEntity.SLOTS);
		checkContainerDataCount(data, DATA);
		this.container = container;
		this.data = data;
		this.addSlot(new Slot(container, KilnBlockEntity.INPUT, 48, 35, Slot.Section.INPUT));
		this.addSlot(new Slot(container, KilnBlockEntity.OUTPUT, 112, 35, Slot.Section.RESULT) {
			@Override
			public boolean mayPlace(ItemStack stack) {
				return false;
			}
		});
		this.addStandardInventorySlots(inventory, 8, 84);
		this.addDataSlots(data);
	}

	public int stored() {
		return this.data.get(STORED);
	}

	public int progress() {
		return this.data.get(PROGRESS);
	}

	public int total() {
		return this.data.get(TOTAL);
	}

	public Light light() {
		return Light.at(this.data.get(LIGHT));
	}

	public RedstoneMode mode() {
		return RedstoneMode.at(this.data.get(MODE));
	}

	/** The button is the index of a redstone mode. */
	@Override
	public boolean clickMenuButton(Player player, int button) {
		if (button < 0 || button >= RedstoneMode.values().length) return false;
		this.data.set(MODE, button);
		return true;
	}

	@Override
	public boolean stillValid(Player player) {
		return this.container.stillValid(player);
	}

	@Override
	public ItemStack quickMoveStack(Player player, int index) {
		Slot slot = this.slots.get(index);
		if (!slot.hasItem()) return ItemStack.EMPTY;
		ItemStack stack = slot.getItem();
		ItemStack before = stack.copy();
		boolean moved = index < PLAYER_SLOTS
				? this.moveItemStackTo(stack, PLAYER_SLOTS, END, true)
				: this.moveItemStackTo(stack, KilnBlockEntity.INPUT, KilnBlockEntity.INPUT + 1, false);
		if (!moved) return ItemStack.EMPTY;
		if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY);
		else slot.setChanged();
		slot.onTake(player, stack);
		return before;
	}
}
