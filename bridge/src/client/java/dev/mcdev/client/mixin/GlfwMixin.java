package dev.mcdev.client.mixin;

//? if <26.4 {
/*import java.util.function.LongSupplier;

import com.mojang.blaze3d.platform.GLX;
import dev.mcdev.client.ClientBridge;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Starts GLFW without a display server. SDL, which replaced it, takes this from the environment.
@Mixin(GLX.class)
abstract class GlfwMixin {
	@Inject(method = "_initGlfw", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwInit()Z", remap = false))
	private static void mcdev$withoutDisplay(CallbackInfoReturnable<LongSupplier> info) {
		if (ClientBridge.HEADLESS) GLFW.glfwInitHint(GLFW.GLFW_PLATFORM, GLFW.GLFW_PLATFORM_NULL);
	}
}
*///?}
