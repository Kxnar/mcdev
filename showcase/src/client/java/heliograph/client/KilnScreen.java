package heliograph.client;

import java.util.ArrayList;
import java.util.List;

import heliograph.Heliograph;
import heliograph.KilnBlockEntity;
import heliograph.KilnMenu;
import heliograph.Light;
import heliograph.RedstoneMode;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.player.Inventory;

final class KilnScreen extends AbstractContainerScreen<KilnMenu> {
	private static final Identifier TEXTURE = Heliograph.id("textures/gui/container/kiln.png");
	private static final int TITLE = 0xFFF3E3BC, LABEL = 0xFF9DB8B4, EMPTY = 0xFF0C1E22, DIM = 0xFF24454A;
	private static final RedstoneMode[] MODES = RedstoneMode.values();
	private static final int ICONS_U = 176, ICON = 10;

	KilnScreen(KilnMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title);
	}

	private Part store() {
		return new Part("kiln.light_store", "gauge", Component.translatable("gui.heliograph.lumens", this.menu.stored(), KilnBlockEntity.CAPACITY),
				this.menu.stored(), KilnBlockEntity.CAPACITY, this.leftPos + 13, this.topPos + 19, 10, 50);
	}

	private Part progress() {
		int percent = this.menu.total() == 0 ? 0 : 100 * this.menu.progress() / this.menu.total();
		return new Part("kiln.progress", "progress", Component.translatable("gui.heliograph.progress", percent), this.menu.progress(), this.menu.total(), this.leftPos + 73, this.topPos + 36, 32, 14);
	}

	private Part light() {
		Light light = this.menu.light();
		return new Part("kiln.light", "indicator", Component.translatable("gui.heliograph.light", light.text(), light.speed, light.cost), light.speed, null, this.leftPos + 73, this.topPos + 56, 32, 5);
	}

	private Part mode(int index) {
		return new Part("kiln.mode." + MODES[index].id(), "button", MODES[index].text(), index == this.menu.mode().ordinal() ? 1 : 0, 1, this.leftPos + 149, this.topPos + 18 + index * 17, 16, 16);
	}

	List<Part> parts() {
		List<Part> out = new ArrayList<>(List.of(this.store(), this.progress(), this.light()));
		for (int i = 0; i < MODES.length; i++) out.add(this.mode(i));
		return out;
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics) {
		super.extractBackground(graphics);
		graphics.blit(GuiPipeline.TEXTURED, TEXTURE, this.leftPos, this.topPos, 0, 0, this.imageWidth, this.imageHeight, 256, 256);
		int color = this.menu.light().color;

		Part store = this.store();
		graphics.fill(store.x(), store.y(), store.x() + store.width(), store.y() + store.height(), EMPTY);
		int top = store.y() + store.height() - store.filled(store.height());
		graphics.fillGradient(store.x(), top, store.x() + store.width(), store.y() + store.height(), color, darker(color));
		for (int y = store.y() + 9; y < store.y() + store.height(); y += 10) graphics.fill(store.x(), y, store.x() + 3, y + 1, 0x90000000);

		Part progress = this.progress();
		this.arrow(graphics, progress, progress.width(), DIM);
		this.arrow(graphics, progress, progress.filled(progress.width()), color);

		Part light = this.light();
		for (int i = 0; i < 4; i++) {
			int x = light.x() + i * 8;
			graphics.fill(x + 1, light.y(), x + 7, light.y() + light.height(), i < light.value().intValue() ? color : DIM);
		}

		for (int i = 0; i < MODES.length; i++) {
			Part mode = this.mode(i);
			boolean chosen = mode.value().intValue() == 1;
			graphics.fill(mode.x(), mode.y(), mode.x() + mode.width(), mode.y() + mode.height(), chosen ? 0xFFC8963E : 0xFF24454A);
			graphics.fill(mode.x() + 1, mode.y() + 1, mode.x() + mode.width() - 1, mode.y() + mode.height() - 1, mode.contains(graphics.mouseX(), graphics.mouseY()) ? 0xFF2E5A5F : chosen ? 0xFF3B3A26 : 0xFF14292D);
			graphics.blit(GuiPipeline.TEXTURED, TEXTURE, mode.x() + 3, mode.y() + 3, ICONS_U + i * ICON, 0, ICON, ICON, 256, 256);
		}
	}

	/** An arrow of single-pixel columns, cut off after some of its width. */
	private void arrow(GuiGraphicsExtractor graphics, Part at, int width, int color) {
		int middle = at.y() + at.height() / 2, head = at.width() - at.height() / 2;
		for (int x = 0; x < width; x++) {
			int half = x < head ? 2 : at.width() - x;
			graphics.fill(at.x() + x, middle - half, at.x() + x + 1, middle + half, color);
		}
	}

	private static int darker(int argb) {
		return argb & 0xFF000000 | argb >> 1 & 0x7F7F7F;
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics) {
		graphics.text(this.font, this.title, this.titleLabelX, this.titleLabelY, TITLE, false);
		graphics.text(this.font, this.playerInventoryTitle, this.inventoryLabelX, this.inventoryLabelY, LABEL, false);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		super.extractRenderState(graphics);
		for (Part part : this.parts()) {
			if (part.contains(graphics.mouseX(), graphics.mouseY())) graphics.setTooltipForNextFrame(this.font, part.text(), graphics.mouseX(), graphics.mouseY());
		}
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		for (int i = 0; i < MODES.length; i++) {
			if (!this.mode(i).contains(event.x(), event.y())) continue;
			this.minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK));
			this.minecraft.gameMode.handleInventoryButtonClick(this.menu.containerId, i);
			return true;
		}
		return super.mouseClicked(event, doubleClick);
	}
}
