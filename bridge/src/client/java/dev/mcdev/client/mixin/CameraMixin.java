package dev.mcdev.client.mixin;

import dev.mcdev.client.View;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
abstract class CameraMixin {
	@Inject(method = "alignWithEntity", at = @At("RETURN"))
	private void mcdev$override(float partialTicks, CallbackInfo info) {
		View.apply((Camera) (Object) this);
	}
}
