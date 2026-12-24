//? if >=1.20.5 && <26.4 {
/*package dev.mcdev.client.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import dev.mcdev.client.ClientBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// GLFW's stand-in for a display stretches the window to the upper limit, and there is no desktop to need one.
//? if >=26.1 {
@Mixin(net.minecraft.client.Minecraft.class)
//?} else if >=1.21.11 {
/^@Mixin(com.mojang.blaze3d.opengl.GlDevice.class)
^///?} else
/^@Mixin(com.mojang.blaze3d.platform.Window.class)^/
abstract class SizeLimitMixin {
	@WrapWithCondition(method = "<init>", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSetWindowSizeLimits(JIIII)V", remap = false))
	private boolean mcdev$limit(long window, int minWidth, int minHeight, int maxWidth, int maxHeight) {
		return !ClientBridge.HEADLESS;
	}
}
*///?}
