package dev.mcdev.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcdev.Bridge;
import dev.mcdev.Randomness;
import dev.mcdev.Trace;
import dev.mcdev.client.ClientBridge;
import dev.mcdev.client.Frames;
import dev.mcdev.client.Input;
import net.minecraft.client.Minecraft;
import net.minecraft.util.profiling.ProfilerFiller;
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

	@ModifyReturnValue(method = "constructProfiler", at = @At("RETURN"))
	private ProfilerFiller mcdev$trace(ProfilerFiller original) {
		return Trace.wrap("client", original);
	}

	@Inject(method = "tick", at = @At("RETURN"))
	private void mcdev$endTick(CallbackInfo info) {
		ClientBridge.endTick();
	}

	//? if >=26.1 {
	/** Some of the interface moves on before the drawing itself starts. */
	@Inject(method = "renderFrame", at = @At("HEAD"))
	private void mcdev$beginFrame(CallbackInfo info) {
		Randomness.drawing(true);
		Frames.begin();
	}

	@Inject(method = "renderFrame", at = @At("RETURN"))
	//?} else
	/*@Inject(method = "runTick", at = @At("RETURN"))*/
	private void mcdev$endFrame(CallbackInfo info) {
		ClientBridge.endFrame();
	}

	//? if >=1.21.11 {
	@Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V", at = @At("HEAD"))
	//?} else if >=1.20.5 {
	/*@Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;Z)V", at = @At("HEAD"))
	*///?} else
	/*@Inject(method = "clearLevel(Lnet/minecraft/client/gui/screens/Screen;)V", at = @At("HEAD"))*/
	private void mcdev$leaving(CallbackInfo info) {
		ClientBridge.leaving();
	}

	/** The test window never has the desktop's focus, and must behave as if it did. */
	@Inject(method = "isWindowActive", at = @At("HEAD"), cancellable = true)
	private void mcdev$active(CallbackInfoReturnable<Boolean> info) {
		if (Bridge.ACTIVE) info.setReturnValue(true);
	}

	//? if >=26.1 && <26.4 {
	/*@com.llamalad7.mixinextras.injector.v2.WrapWithCondition(method = "*", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwShowWindow(J)V", remap = false))
	private boolean mcdev$show(long window) {
		return !ClientBridge.HIDDEN;
	}
	*///?}

	// Off the interactive desktop, such as in a service, Windows never takes a picture for the screen, and Vulkan waits a
	// second for that in every frame. Nobody sees a hidden window, so the game draws without handing its frames over.
	//? if >=26.4 {
	@com.llamalad7.mixinextras.injector.v2.WrapWithCondition(method = "renderFrame", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/device/GpuSurface;acquireNextTexture()V"))
	private boolean mcdev$forScreen(com.mojang.renderpearl.api.device.GpuSurface surface) {
		return !(ClientBridge.HIDDEN && Bridge.WINDOWS);
	}
	//?} else if >=26.2 {
	/*@com.llamalad7.mixinextras.injector.v2.WrapWithCondition(method = "renderFrame", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/GpuSurface;acquireNextTexture()V"))
	private boolean mcdev$forScreen(com.mojang.blaze3d.systems.GpuSurface surface) {
		return !(ClientBridge.HIDDEN && Bridge.WINDOWS);
	}
	*///?}

	// Around the calls and not inside the methods, where a mod that cancels them could come first.

	@WrapOperation(method = "handleKeybinds", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;startUseItem()V"))
	private void mcdev$use(Minecraft game, Operation<Void> original) {
		if (Input.mayFire(this.hitResult)) original.call(game);
	}

	@WrapOperation(method = "handleKeybinds", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;startAttack()Z"))
	private boolean mcdev$attack(Minecraft game, Operation<Boolean> original) {
		return Input.mayFire(this.hitResult) && original.call(game);
	}

	@Inject(method = "startUseItem", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;isDestroying()Z"))
	private void mcdev$used(CallbackInfo info) {
		Input.reachedGame();
	}

	@Inject(method = "startAttack", at = @At(value = "FIELD", target = "Lnet/minecraft/client/Minecraft;missTime:I", ordinal = 0))
	private void mcdev$attacked(CallbackInfoReturnable<Boolean> info) {
		Input.reachedGame();
	}
}
