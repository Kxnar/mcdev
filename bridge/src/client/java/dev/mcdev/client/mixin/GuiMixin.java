package dev.mcdev.client.mixin;

import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import dev.mcdev.client.Screens;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Gui.class)
abstract class GuiMixin {
	@Shadow
	private Screen screen;

	@Inject(method = "setScreen", at = @At("HEAD"))
	private void mcdev$before(Screen next, CallbackInfo info, @Share("before") LocalRef<Screen> before) {
		before.set(this.screen);
	}

	@Inject(method = "setScreen", at = @At("RETURN"))
	private void mcdev$after(Screen next, CallbackInfo info, @Share("before") LocalRef<Screen> before) {
		Screens.opened(before.get(), this.screen);
	}
}
