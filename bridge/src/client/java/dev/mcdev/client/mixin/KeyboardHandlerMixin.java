package dev.mcdev.client.mixin;

import dev.mcdev.Bridge;
import dev.mcdev.client.Input;
import net.minecraft.client.KeyboardHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Keeps copy and paste inside the game. */
@Mixin(KeyboardHandler.class)
abstract class KeyboardHandlerMixin {
	@Inject(method = "getClipboard", at = @At("HEAD"), cancellable = true)
	private void mcdev$paste(CallbackInfoReturnable<String> info) {
		if (Bridge.ACTIVE) info.setReturnValue(Input.clipboard());
	}

	@Inject(method = "setClipboard", at = @At("HEAD"), cancellable = true)
	private void mcdev$copy(String text, CallbackInfo info) {
		if (!Bridge.ACTIVE) return;
		if (!text.isEmpty()) Input.clipboard(text);
		info.cancel();
	}
}
