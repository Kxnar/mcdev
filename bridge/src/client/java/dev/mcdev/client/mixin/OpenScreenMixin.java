package dev.mcdev.client.mixin;

import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import dev.mcdev.client.Screens;
//? if >=26.1 {
import net.minecraft.client.gui.Gui;
//?} else
/*import net.minecraft.client.Minecraft;*/
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if >=26.1 {
@Mixin(Gui.class)
//?} else
/*@Mixin(Minecraft.class)*/
abstract class OpenScreenMixin {
	@Shadow
	//? if >=26.1 {
	private Screen screen;
	//?} else
	/*public Screen screen;*/

	@Inject(method = "setScreen", at = @At("HEAD"))
	private void mcdev$before(Screen next, CallbackInfo info, @Share("before") LocalRef<Screen> before) {
		before.set(this.screen);
	}

	@Inject(method = "setScreen", at = @At("RETURN"))
	private void mcdev$after(Screen next, CallbackInfo info, @Share("before") LocalRef<Screen> before) {
		Screens.opened(before.get(), this.screen);
	}
}
