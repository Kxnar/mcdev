package dev.mcdev.client.mixin;

import java.util.List;

import com.llamalad7.mixinextras.sugar.Local;
import dev.mcdev.Bridge;
import dev.mcdev.client.Screens;
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor;
//?} else
/*import net.minecraft.client.gui.GuiGraphics;*/
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if >=26.1 {
@Mixin(GuiGraphicsExtractor.class)
//?} else
/*@Mixin(GuiGraphics.class)*/
abstract class TooltipMixin {
	//? if >=26.1 {
	@Inject(method = "tooltip", at = @At("HEAD"))
	//?} else if >=1.21.11 {
	/*@Inject(method = "renderTooltip(Lnet/minecraft/client/gui/Font;Ljava/util/List;IILnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;Lnet/minecraft/resources/Identifier;)V", at = @At("HEAD"))
	*///?} else
	/*@Inject(method = "renderTooltipInternal", at = @At("HEAD"))*/
	private void mcdev$tooltip(CallbackInfo info, @Local(argsOnly = true) List<ClientTooltipComponent> lines) {
		if (Bridge.ACTIVE) Screens.tooltip(lines);
	}
}
