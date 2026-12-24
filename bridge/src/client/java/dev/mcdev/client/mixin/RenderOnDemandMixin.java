package dev.mcdev.client.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import dev.mcdev.client.RenderOnDemand;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Leaves out whole frames. Where another mod changed these calls, the hooks do not apply and every frame is drawn. */
@Mixin(Minecraft.class)
abstract class RenderOnDemandMixin {
	//? if >=26.1 {
	@WrapWithCondition(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;renderFrame(Z)V"), require = 0)
	private boolean mcdev$frame(Minecraft minecraft, boolean inGame) {
		return !RenderOnDemand.skip(inGame);
	}
	//?} else if >=1.20.5 {
	/*@WrapWithCondition(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;render(Lnet/minecraft/client/DeltaTracker;Z)V"), require = 0)
	private boolean mcdev$frame(net.minecraft.client.renderer.GameRenderer renderer, net.minecraft.client.DeltaTracker time, boolean inGame) {
		return !RenderOnDemand.skip(inGame);
	}
	*///?} else {
	/*@WrapWithCondition(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;render(FJZ)V"), require = 0)
	private boolean mcdev$frame(net.minecraft.client.renderer.GameRenderer renderer, float partial, long time, boolean inGame) {
		return !RenderOnDemand.skip(inGame);
	}
	*///?}

	//? if >=1.21.11 && <26.1 {
	/*@WrapWithCondition(method = "runTick", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;blitToScreen()V"), require = 0)
	private boolean mcdev$blit(com.mojang.blaze3d.pipeline.RenderTarget target) {
		return !RenderOnDemand.skipped();
	}
	*///?} else if <1.21.11 {
	/*@WrapWithCondition(method = "runTick", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;blitToScreen(II)V"), require = 0)
	private boolean mcdev$blit(com.mojang.blaze3d.pipeline.RenderTarget target, int width, int height) {
		return !RenderOnDemand.skipped();
	}
	*///?}

	//? if <26.1 {
	/*// It waits without noticing new work, and the loop has rested already.
	@WrapWithCondition(method = "runTick", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;limitDisplayFPS(I)V"), require = 0)
	private boolean mcdev$limit(int limit) {
		return !RenderOnDemand.skipped();
	}
	*///?}
}
