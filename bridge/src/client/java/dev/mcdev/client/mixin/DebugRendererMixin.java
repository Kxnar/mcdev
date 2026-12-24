//? if <1.21.11 {
/*package dev.mcdev.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.mcdev.client.View;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.debug.DebugRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(DebugRenderer.class)
abstract class DebugRendererMixin {
	@Inject(method = "render", at = @At("RETURN"))
	private void mcdev$highlights(PoseStack pose, MultiBufferSource.BufferSource buffers, double x, double y, double z, CallbackInfo info) {
		View.lines(pose, buffers, x, y, z);
	}
}
*///?}
