package dev.mcdev.client.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import dev.mcdev.Bridge;
import dev.mcdev.client.Input;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Leaves the desktop's pointer alone and reports virtually held keys. */
@Mixin(InputConstants.class)
abstract class InputConstantsMixin {
	@Inject(method = {"grabMouse", "releaseMouse"}, at = @At("HEAD"), cancellable = true)
	private static void mcdev$leavePointer(Window window, double x, double y, CallbackInfo info) {
		if (Bridge.ACTIVE) info.cancel();
	}

	@Inject(method = "isKeyDown", at = @At("HEAD"), cancellable = true)
	private static void mcdev$held(int key, CallbackInfoReturnable<Boolean> info) {
		if (Input.isDown(key)) info.setReturnValue(true);
	}
}
