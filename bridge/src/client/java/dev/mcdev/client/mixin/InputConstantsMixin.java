package dev.mcdev.client.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.platform.InputConstants;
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
	//? if >=26.4 {
	@Inject(method = {"grabMouse", "releaseMouse"}, at = @At("HEAD"), cancellable = true)
	//?} else
	/*@Inject(method = "grabOrReleaseMouse", at = @At("HEAD"), cancellable = true)*/
	private static void mcdev$leavePointer(CallbackInfo info) {
		if (Bridge.ACTIVE) info.cancel();
	}

	@Inject(method = "isKeyDown", at = @At("HEAD"), cancellable = true)
	private static void mcdev$held(CallbackInfoReturnable<Boolean> info, @Local(argsOnly = true) int key) {
		if (Input.isDown(key)) info.setReturnValue(true);
	}
}
