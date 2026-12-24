package dev.mcdev.client.mixin;

import dev.mcdev.Bridge;
import net.minecraft.client.server.IntegratedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The test world is never opened to other machines. */
@Mixin(IntegratedServer.class)
abstract class IntegratedServerMixin {
	//? if >=26.1 {
	@Inject(method = "publishServer(Lnet/minecraft/server/MinecraftServer$MultiplayerScope;I)Z", at = @At("HEAD"), cancellable = true)
	//?} else
	/*@Inject(method = "publishServer", at = @At("HEAD"), cancellable = true)*/
	private void mcdev$private(CallbackInfoReturnable<Boolean> info) {
		if (Bridge.ACTIVE) info.setReturnValue(false);
	}
}
