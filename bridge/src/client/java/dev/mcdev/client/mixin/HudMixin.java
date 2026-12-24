package dev.mcdev.client.mixin;

import dev.mcdev.client.Screens;
//? if >=26.1 {
import net.minecraft.client.gui.Hud;
//?} else
/*import net.minecraft.client.gui.Gui;*/
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if >=26.1 {
@Mixin(Hud.class)
//?} else
/*@Mixin(Gui.class)*/
abstract class HudMixin {
	@Inject(method = "setOverlayMessage", at = @At("HEAD"))
	private void mcdev$actionBar(Component text, boolean animate, CallbackInfo info) {
		Screens.message("action_bar", text);
	}

	@Inject(method = "setTitle", at = @At("HEAD"))
	private void mcdev$title(Component text, CallbackInfo info) {
		Screens.message("title", text);
	}

	@Inject(method = "setSubtitle", at = @At("HEAD"))
	private void mcdev$subtitle(Component text, CallbackInfo info) {
		Screens.message("subtitle", text);
	}
}
