package dev.mcdev.client.mixin;

import dev.mcdev.client.Screens;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Screen.class)
abstract class ScreenMixin {
	//? if >=1.21.11 {
	@Inject(method = {"init(II)V", "rebuildWidgets", "resize", "clearWidgets"}, at = @At("RETURN"))
	//?} else
	/*@Inject(method = {"init(Lnet/minecraft/client/Minecraft;II)V", "rebuildWidgets", "resize", "clearWidgets"}, at = @At("RETURN"))*/
	private void mcdev$laidOut(CallbackInfo info) {
		Screens.changed();
	}
}
