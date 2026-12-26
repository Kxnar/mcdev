package dev.mcdev.client.mixin;

import dev.mcdev.client.Frames;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
	@Inject(method = "render", at = @At("HEAD"))
	private void mcdev$begin(CallbackInfo info) {
		//? if <26.1
		/*Frames.begin();*/
		Frames.drawing(true);
	}

	//? if >=26.1 {
	@Inject(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/render/GuiRenderer;render()V"))
	//?} else if >=1.21.11 {
	/*@Inject(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/render/GuiRenderer;render(Lcom/mojang/blaze3d/buffers/GpuBufferSlice;)V"))
	*///?} else
	/*@Inject(method = "render", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;clear(IZ)V", ordinal = 0))*/
	private void mcdev$beforeInterface(CallbackInfo info) {
		Frames.beforeInterface();
	}

	@Inject(method = "render", at = @At("RETURN"))
	private void mcdev$end(CallbackInfo info) {
		Frames.drawing(false);
	}
}
