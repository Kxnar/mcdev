//? if >=26.4 {
package dev.mcdev.client.mixin;

import dev.mcdev.Bridge;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
abstract class MouseHandlerMixin {
	/** The virtual pointer has its own position, unrelated to the desktop's. */
	@Inject(method = "resyncMousePosition", at = @At("HEAD"), cancellable = true)
	private void mcdev$ownPointer(CallbackInfo info) {
		if (Bridge.ACTIVE) info.cancel();
	}
}
//?}
