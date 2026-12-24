package dev.mcdev.client.mixin;

import com.mojang.blaze3d.platform.Window;
import dev.mcdev.client.ClientBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
//? if >=26.4 {
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
//?} else {
/*import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
*///?}

/** Keeps the window off the desktop when the run asks for that. The game draws the same frames. */
@Mixin(Window.class)
abstract class WindowMixin {
	//? if >=26.4 {
	@WrapOperation(method = "*", at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_ShowWindow(J)Z", remap = false))
	private boolean mcdev$show(long window, Operation<Boolean> original) {
		return ClientBridge.HIDDEN || original.call(window);
	}
	//?} else if >=26.1 {
	/*@Inject(method = "createGlfwWindow", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwCreateWindow(IILjava/lang/CharSequence;JJ)J", remap = false))
	private static void mcdev$hint(CallbackInfoReturnable<Long> info) {
		if (ClientBridge.HEADLESS) GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_CREATION_API, GLFW.GLFW_EGL_CONTEXT_API);
	}
	*///?} else {
	/*@Inject(method = "<init>", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwCreateWindow(IILjava/lang/CharSequence;JJ)J", remap = false))
	private void mcdev$hint(CallbackInfo info) {
		if (ClientBridge.HIDDEN) GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, 0);
		if (ClientBridge.HEADLESS) GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_CREATION_API, GLFW.GLFW_EGL_CONTEXT_API);
	}
	*///?}
}
