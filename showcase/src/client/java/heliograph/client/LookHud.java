package heliograph.client;

import java.util.List;

import heliograph.ChamberBlockEntity;
import heliograph.ChamberPart;
import heliograph.HeliostatBlockEntity;
import heliograph.KilnBlockEntity;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/** Names the machine under the crosshair and shows how full it is. */
final class LookHud implements HudElement {
	private static final int WIDTH = 120, TOP = 8;

	private record Info(Component name, Component line, int color, int stored, int capacity) {
	}

	private static Info look() {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.level == null || minecraft.gui.screen() != null) return null;
		if (!(minecraft.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) return null;
		var state = minecraft.level.getBlockState(hit.getBlockPos());
		BlockEntity entity = minecraft.level.getBlockEntity(hit.getBlockPos());
		if (entity == null && state.getBlock() instanceof ChamberPart) entity = ChamberBlockEntity.around(minecraft.level, hit.getBlockPos());
		return switch (entity) {
			case KilnBlockEntity kiln -> new Info(kiln.getDisplayName(), Component.translatable("gui.heliograph.lumens", kiln.stored(), KilnBlockEntity.CAPACITY), kiln.light().color, kiln.stored(), KilnBlockEntity.CAPACITY);
			case ChamberBlockEntity chamber when chamber.formed() -> new Info(chamber.getBlockState().getBlock().getName(), Component.translatable("gui.heliograph.lumens", chamber.stored(), ChamberBlockEntity.CAPACITY), chamber.lens().color, chamber.stored(), ChamberBlockEntity.CAPACITY);
			case ChamberBlockEntity chamber -> new Info(chamber.getBlockState().getBlock().getName(), Component.translatable("gui.heliograph.missing", chamber.missing()), 0xFFE0674F, 26 - chamber.missing(), 26);
			case HeliostatBlockEntity heliostat -> new Info(heliostat.getBlockState().getBlock().getName(), Component.translatable(heliostat.shining() ? "gui.heliograph.shining" : "gui.heliograph.dark"), heliostat.light().color, heliostat.shining() ? 1 : 0, 1);
			case null, default -> null;
		};
	}

	private static Part panel(Info info) {
		int left = (Minecraft.getInstance().getWindow().getGuiScaledWidth() - WIDTH) / 2;
		return new Part("hud", "overlay", info.name, null, null, left, TOP, WIDTH, 34);
	}

	private static Part gauge(Info info) {
		Part panel = panel(info);
		return new Part("hud.gauge", "gauge", info.line, info.stored, info.capacity, panel.x() + 6, TOP + 26, WIDTH - 12, 3);
	}

	static List<Part> parts() {
		Info info = look();
		return info == null ? List.of() : List.of(panel(info), gauge(info));
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		Info info = look();
		if (info == null) return;
		var font = Minecraft.getInstance().font;
		Part panel = panel(info), gauge = gauge(info);
		graphics.fill(panel.x(), panel.y(), panel.x() + panel.width(), panel.y() + panel.height(), 0xE0102226);
		graphics.outline(panel.x(), panel.y(), panel.width(), panel.height(), 0xFFC8963E);
		graphics.text(font, info.name, panel.x() + 6, panel.y() + 5, 0xFFF3E3BC, false);
		graphics.text(font, info.line, panel.x() + 6, panel.y() + 15, 0xFF9DB8B4, false);
		graphics.fill(gauge.x(), gauge.y(), gauge.x() + gauge.width(), gauge.y() + gauge.height(), 0xFF24454A);
		graphics.fill(gauge.x(), gauge.y(), gauge.x() + gauge.filled(gauge.width()), gauge.y() + gauge.height(), info.color);
	}
}
