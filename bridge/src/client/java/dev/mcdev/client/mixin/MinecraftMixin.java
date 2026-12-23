package dev.mcdev.client.mixin;

import dev.mcdev.Bridge;
import dev.mcdev.client.ClientBridge;
import dev.mcdev.client.Input;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {
	@Shadow
	public HitResult hitResult;

	@Inject(method = "tick", at = @At("RETURN"))
	private void mcdev$endTick(CallbackInfo info) {
		ClientBridge.endTick();
	}

	@Inject(method = "renderFrame", at = @At("RETURN"))
	private void mcdev$endFrame(CallbackInfo info) {
		ClientBridge.endFrame();
	}

	@Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V", at = @At("HEAD"))
	private void mcdev$leaving(Screen screen, boolean keepResourcePacks, boolean stopSound, CallbackInfo info) {
		ClientBridge.leaving();
	}

	/** The test window never has the desktop's focus, and must behave as if it did. */
	@Inject(method = "isWindowActive", at = @At("HEAD"), cancellable = true)
	private void mcdev$active(CallbackInfoReturnable<Boolean> info) {
		if (Bridge.ACTIVE) info.setReturnValue(true);
	}

	@Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
	private void mcdev$use(CallbackInfo info) {
		if (!Input.mayFire(this.hitResult)) info.cancel();
	}

	@Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
	private void mcdev$attack(CallbackInfoReturnable<Boolean> info) {
		if (!Input.mayFire(this.hitResult)) info.setReturnValue(false);
	}
}
