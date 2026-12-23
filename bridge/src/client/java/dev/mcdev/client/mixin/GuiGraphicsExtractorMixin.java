package dev.mcdev.client.mixin;

import java.util.List;

import com.llamalad7.mixinextras.sugar.Local;
import dev.mcdev.Bridge;
import dev.mcdev.client.Screens;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GuiGraphicsExtractor.class)
abstract class GuiGraphicsExtractorMixin {
	@Inject(method = "tooltip", at = @At("HEAD"))
	private void mcdev$tooltip(CallbackInfo info, @Local(argsOnly = true) List<ClientTooltipComponent> lines) {
		if (Bridge.ACTIVE) Screens.tooltip(lines);
	}
}
